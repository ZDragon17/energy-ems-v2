package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.common.realtime.RealtimePushService;
import com.energy.workorder.WorkOrder;
import com.energy.workorder.WorkOrderService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 第10站：真实HTTP/PG状态机与CAS；真实事务下观察提交后发布调用，不代表浏览器收到。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false",
        "spring.datasource.hikari.maximum-pool-size=10",
        "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '12s'; SET statement_timeout = '20s'"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class WorkOrderInternalsIT extends AbstractIT {
    private static final String PASS = "workorder-internals-pass";
    @Autowired private WorkOrderService service;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoSpyBean private RealtimePushService push;
    private final List<Long> tenants = new ArrayList<>();
    private Long tenant, otherTenant, site, site2, admin, worker, unbound, foreignUser;
    private String adminToken, workerToken, unboundToken, foreignToken, suffix;

    @BeforeEach
    void fixture() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString().replace("-", "");
        tenant = newTenant();
        otherTenant = newTenant();
        site = newSite(tenant);
        // 同租户第二站点：独立验收的跨站点归属校验用（须在登录前建好并绑定，会话冻结可见站点）
        site2 = newSite(tenant);
        Long otherSite = newSite(otherTenant);
        admin = user(tenant, "admin", site, true);
        worker = user(tenant, "worker", site, false);
        unbound = user(tenant, "unbound", null, false);
        foreignUser = user(otherTenant, "foreign", otherSite, true);
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", admin, site2);
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", worker, site2);
        adminToken = login("admin" + suffix);
        workerToken = login("worker" + suffix);
        unboundToken = login("unbound" + suffix);
        foreignToken = login("foreign" + suffix);
        clearInvocations(push);
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        for (Long t : tenants) {
            for (Long u : jdbcTemplate.queryForList("SELECT id FROM sys_user WHERE tenant_id=?", Long.class, t)) StpUtil.logout(u);
            jdbcTemplate.update("DELETE FROM work_order_event_outbox WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM work_order_event WHERE order_id IN (SELECT id FROM work_order WHERE tenant_id=?)", t);
            jdbcTemplate.update("DELETE FROM work_order WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM alert_record WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", t);
            jdbcTemplate.update("DELETE FROM user_site WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", t);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", t);
            jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM sys_role WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM site WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id=?", t);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id=?", t);
        }
        TenantContext.clear();
    }

    @Test
    void createValidatesAssigneeAndUsesServerOwnedFields() {
        for (Long invalid : List.of(Long.MAX_VALUE, foreignUser)) {
            expect(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", "非法派单", "assigneeId", invalid), adminToken, 400);
            assertEquals(0L, countOrders());
            assertEquals(0L, countEvents());
        }
        long id = ok(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", "有效派单",
                "assigneeId", worker, "tenantId", otherTenant, "status", "closed", "createBy", foreignUser), adminToken).path("id").asLong();
        assertEquals(tenant, jdbcTemplate.queryForObject("SELECT tenant_id FROM work_order WHERE id=?", Long.class, id));
        assertEquals(admin, jdbcTemplate.queryForObject("SELECT create_by FROM work_order WHERE id=?", Long.class, id));
        assertEquals(worker, jdbcTemplate.queryForObject("SELECT assignee_id FROM work_order WHERE id=?", Long.class, id));
        assertEquals("open", status(id));
        long noAssignee = create("无处理人");
        assertNull(jdbcTemplate.queryForObject("SELECT assignee_id FROM work_order WHERE id=?", Long.class, noAssignee));
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", foreignUser), adminToken, 400);
        // 同租户但站点不可见（无 user_site 绑定）：建单指定与后续派单均 400（冻结门 m00312：管理员可见 ≠ 处理人可见）
        expect(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", "建单指定不可见", "assigneeId", unbound), adminToken, 400);
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", unbound), adminToken, 400);
        assertEquals(2L, countEvents());
    }

    @Test
    void stateMachineRecordsOnlySuccessfulActionsAndAssignIsNotIdempotent() {
        long id = create("状态机");
        transition(id, "start", "尚未派单", 403);
        transition(id, "unknown", "未知动作", 400);
        for (int i = 0; i < 2; i++) ok(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", admin), adminToken);
        transition(id, "resolve", "尚未开始", 409);
        transition(id, "start", "开始", 200);
        transition(id, "start", "重复开始", 409);
        transition(id, "resolve", " ", 409);
        transition(id, "resolve", "检查完成", 200);
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", worker), adminToken, 409);
        // 获指派的管理员提交结果后仍须独立验收。resolved 状态仅允许 close/reopen。
        transition(id, "close", "验收记录", 409);
        transition(id, "cancel", "借道关闭", 409);
        transition(id, "start", "", 409);
        assertEquals("resolved", status(id));
        // 管理员重开后可改派，再由新处理人提交、管理员验收。
        transition(id, "reopen", "证据不足，返工", 200);
        ok(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", worker), adminToken);
        transitionAs(workerToken, id, "resolve", "补充处理", 200);
        transition(id, "close", "验收通过", 200);
        transition(id, "close", "重复关闭", 409);
        transitionAs(workerToken, id, "start", "不可重开", 409);
        assertEquals("closed", status(id));
        assertEquals("补充处理", jdbcTemplate.queryForObject("SELECT resolve_note FROM work_order WHERE id=?", String.class, id));
        assertNotNull(jdbcTemplate.queryForObject("SELECT finish_time FROM work_order WHERE id=?", Object.class, id));
        assertEquals(List.of("create", "assign", "assign", "start", "resolve", "reopen", "assign", "resolve", "close"), actions(id));
        JsonNode detail = ok(HttpMethod.GET, "/api/work-orders/" + id, null, adminToken);
        assertEquals(9, detail.path("events").size());
        // 返工后的 resolve 由 worker 提交，其余动作由 admin 完成。
        assertEquals(8L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order_event WHERE order_id=? AND operator_id=?", Long.class, id, admin));
        assertEquals(1L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order_event WHERE order_id=? AND operator_id=?", Long.class, id, worker));
        // open 状态时 reopen 借道 processing 目标集同样被动作级规则拦下
        long openOrder = create("未开工想重开");
        transition(openOrder, "reopen", "借道开工", 409);
        // 取消关单（管理员专属）取代旧的直接关闭：open/processing 均可 cancel，closed 为终态
        long cancelled = create("取消关单");
        ok(HttpMethod.POST, "/api/work-orders/" + cancelled + "/assign", Map.of("assigneeId", admin), adminToken);
        transition(cancelled, "cancel", "重复建单，取消", 200);
        assertEquals("closed", status(cancelled));
        transition(cancelled, "cancel", "已取消不可再取消", 409);
        transition(cancelled, "start", "不可重开", 409);
        long processing = create("处理中取消");
        ok(HttpMethod.POST, "/api/work-orders/" + processing + "/assign", Map.of("assigneeId", worker), adminToken);
        transitionAs(workerToken, processing, "start", "", 200);
        transition(processing, "cancel", "需求变更", 200);
        assertEquals("closed", status(processing));
    }

    @Test
    void rolesTenantAndSiteAreSeparateGuards() {
        long id = ok(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", "权限边界", "assigneeId", worker), adminToken).path("id").asLong();
        ok(HttpMethod.GET, "/api/work-orders/" + id, null, workerToken);
        // 管理员虽能查看本站工单，未获指派也不能开工或提交处理结果。
        transition(id, "start", "管理员未获指派", 403);
        transitionAs(workerToken, id, "start", "处理人开工", 200);
        transition(id, "resolve", "管理员未获指派", 403);
        // 站点不可见的用户不能操作，执行侧身份也不会赋予验收权限。
        transitionAs(unboundToken, id, "resolve", "站点不可见", 403);
        transitionAs(workerToken, id, "close", "仅管理员验收", 403);
        // 站点/租户隔离守卫不变
        expect(HttpMethod.GET, "/api/work-orders/" + id, null, unboundToken, 403);
        assertEquals(0, ok(HttpMethod.GET, "/api/work-orders", null, unboundToken).size());
        expect(HttpMethod.GET, "/api/work-orders/" + id, null, foreignToken, 404);
        expect(HttpMethod.GET, "/api/work-orders/" + Long.MAX_VALUE, null, adminToken, 404);
        assertEquals("processing", status(id));
        assertEquals(List.of("create", "start"), actions(id));
        assertEquals(worker, jdbcTemplate.queryForObject(
                "SELECT operator_id FROM work_order_event WHERE order_id=? AND action='start'", Long.class, id));
    }

    @Test
    void alertConversionDoesNotDeduplicateOrRequireActiveAlert() {
        Long alert = jdbcTemplate.queryForObject("""
                INSERT INTO alert_record(tenant_id,site_id,level,metric,message,status,occur_time)
                VALUES (?,?,'warn','soc','SOC偏低','active',now()-interval '30 minutes') RETURNING id""",
                Long.class, tenant, site);
        String url = "/api/work-orders/from-alert/" + alert;
        long first = ok(HttpMethod.POST, url, null, adminToken).path("id").asLong();
        long second = ok(HttpMethod.POST, url, null, adminToken).path("id").asLong();
        assertNotEquals(first, second);
        // 指派处理人→处理人执行→管理员验收；关联告警未恢复时验收关闭被拒（防草率关单）
        ok(HttpMethod.POST, "/api/work-orders/" + first + "/assign", Map.of("assigneeId", worker), adminToken);
        transitionAs(workerToken, first, "start", "", 200);
        transitionAs(workerToken, first, "resolve", "人工处理记录", 200);
        transition(first, "close", "验收说明", 409);
        assertEquals("active", jdbcTemplate.queryForObject("SELECT status FROM alert_record WHERE id=?", String.class, alert));
        // 停报超时恢复不算遥测核验：timeout 恢复的告警不可充当验收证据（冻结门 m00359）
        jdbcTemplate.update("UPDATE alert_record SET status='recovered', recover_reason='timeout', recover_time=now() WHERE id=?", alert);
        transition(first, "close", "验收说明", 409);
        // 遥测核验恢复（reason=value 且恢复时间不早于触发）→ 可关闭
        jdbcTemplate.update("UPDATE alert_record SET status='recovered', recover_reason='value', recover_time=now() WHERE id=?", alert);
        transition(first, "close", "验收说明", 200);
        assertEquals("closed", status(first));
        // 告警恢复后转单不受影响（转单不要求告警处于 active）
        long third = ok(HttpMethod.POST, url, null, adminToken).path("id").asLong();
        assertNotEquals(second, third);
        assertEquals(3L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE alert_record_id=?", Long.class, alert));
        assertEquals(List.of("create"), actions(third));
        expect(HttpMethod.POST, url, null, foreignToken, 404);
    }

    @Test
    void closeRejectsCrossSiteAlertAndPostReassignmentOperator() {
        Long alert = jdbcTemplate.queryForObject("""
                INSERT INTO alert_record(tenant_id,site_id,level,metric,message,status,occur_time)
                VALUES (?,?,'warn','temp','2号站点高温','active',now()-interval '20 minutes') RETURNING id""",
                Long.class, tenant, site2);
        long id = ok(HttpMethod.POST, "/api/work-orders/from-alert/" + alert, null, adminToken).path("id").asLong();
        ok(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", worker), adminToken);
        transitionAs(workerToken, id, "start", "", 200);
        transitionAs(workerToken, id, "resolve", "现场处理", 200);
        // 告警归属漂移到本租户其他站点：即使已恢复也不可验收（须同租户且同站点）
        jdbcTemplate.update("UPDATE alert_record SET status='recovered', site_id=?, recover_reason='value', recover_time=now() WHERE id=?", site, alert);
        transition(id, "close", "验收说明", 409);
        jdbcTemplate.update("UPDATE alert_record SET site_id=? WHERE id=?", site2, alert);
        transition(id, "close", "验收说明", 200);
        assertEquals("closed", status(id));
        // 并发改派后，原处理人身份立即失效；新处理人（管理员）接手
        long other = ok(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", "改派竞态", "assigneeId", worker), adminToken).path("id").asLong();
        transitionAs(workerToken, other, "start", "", 200);
        ok(HttpMethod.POST, "/api/work-orders/" + other + "/assign", Map.of("assigneeId", admin), adminToken);
        expect(HttpMethod.POST, "/api/work-orders/" + other + "/transition", Map.of("action", "resolve", "note", "原处理人提交"), workerToken, 403);
        transition(other, "resolve", "管理员接手", 200);
        // 建单时指定处理人只记 create（不额外产生 assign 事件）；之后的改派才是 assign
        assertEquals(List.of("create", "start", "assign", "resolve"), actions(other));
    }

    @Test
    void outerTransactionControlsBothRowsAndAfterCommitPublication() {
        context();
        try {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            WorkOrder committed = tx.execute(s -> {
                WorkOrder order = service.create(site, "提交", null, null, null, null);
                assertEquals(1, actions(order.getId()).size());
                verify(push, never()).workOrderChanged(eq(tenant), eq(site), eq(order.getId()), anyString(), anyString());
                return order;
            });
            assertNotNull(committed);
            assertEquals(1L, jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM work_order_event_outbox
                    WHERE order_id=? AND published_at IS NOT NULL AND publish_attempts=0
                    """, Long.class, committed.getId()));
            verify(push, times(1)).workOrderChanged(tenant, site, committed.getId(), "open", "create");
            WorkOrder rolledBack = tx.execute(s -> {
                WorkOrder order = service.create(site, "回滚", null, null, null, null);
                assertEquals(1, actions(order.getId()).size());
                assertEquals(1L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order_event_outbox WHERE order_id=?",
                        Long.class, order.getId()));
                s.setRollbackOnly();
                return order;
            });
            assertNotNull(rolledBack);
            assertEquals(0L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE id=?", Long.class, rolledBack.getId()));
            assertTrue(actions(rolledBack.getId()).isEmpty());
            assertEquals(0L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order_event_outbox WHERE order_id=?",
                    Long.class, rolledBack.getId()));
            verify(push, never()).workOrderChanged(eq(tenant), eq(site), eq(rolledBack.getId()), anyString(), anyString());
        } finally { TenantContext.clear(); }
    }

    @Test
    void eventInsertFailureRollsBackTheAlreadyInsertedOrder() {
        String fn = "it_wo_event_" + suffix;
        String title = "IT-FAIL-" + suffix;
        jdbcTemplate.execute("CREATE FUNCTION " + fn + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "IF EXISTS(SELECT 1 FROM work_order WHERE id=NEW.order_id AND title='" + title + "') THEN "
                + "RAISE EXCEPTION 'IT event insert rejected'; END IF; RETURN NEW; END $$");
        try {
            jdbcTemplate.execute("CREATE TRIGGER " + fn + " BEFORE INSERT ON work_order_event FOR EACH ROW EXECUTE FUNCTION " + fn + "()");
            context();
            RuntimeException failure = assertThrows(RuntimeException.class, () -> service.create(site, title, null, null, null, null));
            Throwable root = failure;
            while (root.getCause() != null) root = root.getCause();
            assertTrue(root.getMessage().contains("IT event insert rejected"), root.toString());
            assertEquals(0L, countOrders());
            assertEquals(0L, countEvents());
            verify(push, never()).workOrderChanged(eq(tenant), eq(site), anyLong(), anyString(), anyString());
        } finally {
            TenantContext.clear();
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS " + fn + " ON work_order_event");
            jdbcTemplate.execute("DROP FUNCTION " + fn + "()");
        }
    }

    @Test
    void twoRequestsReadOpenThenOnlyOneConditionalUpdateCommits() throws Exception {
        long id = create("真实并发");
        ok(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", worker), adminToken);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<ResponseEntity<JsonNode>>> results = new ArrayList<>();
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                jdbcTemplate.queryForObject("SELECT id FROM work_order WHERE id=? FOR UPDATE", Long.class, id);
                for (int i = 0; i < 2; i++) results.add(pool.submit(() -> request(HttpMethod.POST,
                        "/api/work-orders/" + id + "/transition", Map.of("action", "start"), workerToken)));
                awaitBlockedWorkOrderUpdates(2);
                assertEquals("open", status(id));
            }); // 无论成功/断言失败，都先提交或回滚释放持锁连接，再收请求。
            List<Integer> statuses = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> result : results) {
                ResponseEntity<JsonNode> response = result.get(25, TimeUnit.SECONDS);
                int status = response.getStatusCode().value();
                assertTrue(status == 200 || status == 409, String.valueOf(response.getBody()));
                assertNotNull(response.getBody());
                assertEquals(status == 200 ? 0 : 409, response.getBody().path("code").asInt());
                if (status == 409) assertTrue(response.getBody().toString().contains("工单状态已被他人变更"));
                statuses.add(status);
            }
            Collections.sort(statuses);
            assertEquals(List.of(200, 409), statuses);
            assertEquals("processing", status(id));
            assertEquals(List.of("create", "assign", "start"), actions(id));
            verify(push, times(1)).workOrderChanged(tenant, site, id, "processing", "start");
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "HTTP任务须在fixture清理前退出");
        }
    }

    @Test
    void reassignmentRejectsInFlightResolveEvenFromPreviouslyAssignedAdmin() throws Exception {
        long id = create("改派与提交并发");
        ok(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", admin), adminToken);
        transition(id, "start", "", 200);
        var pool = Executors.newSingleThreadExecutor();
        context();
        try {
            // 持有改派事务。另一连接已读到旧指派，但 UPDATE 须等改派提交后重查条件。
            var pending = new TransactionTemplate(transactionManager).execute(tx -> {
                service.assign(id, worker);
                var result = pool.submit(() -> request(HttpMethod.POST, "/api/work-orders/" + id + "/transition",
                        Map.of("action", "resolve", "note", "旧处理人的结果"), adminToken));
                awaitBlockedWorkOrderUpdates(1);
                return result;
            });
            assertNotNull(pending);
            var response = pending.get(25, TimeUnit.SECONDS);
            assertEquals(409, response.getStatusCode().value(), String.valueOf(response.getBody()));
            assertNotNull(response.getBody());
            assertEquals("工单状态已被他人变更，请刷新后重试", response.getBody().path("message").asText());
            assertEquals("processing", status(id));
            assertEquals(List.of("create", "assign", "start", "assign"), actions(id));
            assertEquals(4L, jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM work_order_event_outbox WHERE order_id=?", Long.class, id));
            transitionAs(workerToken, id, "resolve", "新处理人的结果", 200);
            assertEquals("resolved", status(id));
        } finally {
            TenantContext.clear();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "HTTP任务须在fixture清理前退出");
        }
    }

    private void awaitBlockedWorkOrderUpdates(int expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        int waiting = 0;
        while (System.nanoTime() < deadline) {
            jdbcTemplate.execute("SELECT pg_stat_clear_snapshot()");
            waiting = jdbcTemplate.queryForObject("SELECT count(*) FROM pg_stat_activity a WHERE a.pid<>pg_backend_pid() "
                    + "AND a.datname=current_database() AND a.wait_event_type='Lock' AND a.query ILIKE '%UPDATE work_order%' "
                    + "AND EXISTS(SELECT 1 FROM pg_locks l WHERE l.pid=a.pid AND l.relation='work_order'::regclass)", Integer.class);
            if (waiting == expected) return;
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        }
        assertEquals(expected, waiting, "须观察到真实 UPDATE 等待工单行锁");
    }

    private Long newTenant() {
        Long t = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, "IT-WO-" + UUID.randomUUID());
        tenants.add(t);
        jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,'workorder','工单',1)", t);
        return t;
    }
    /** 复审 CC-01：V84 站点名部分唯一索引后，同租户多站点夹具必须唯一名（site/site2 同 suffix 会撞索引） */
    private Long newSite(Long t) {
        return jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id", Long.class, t, "IT-WO-" + suffix + "-" + SITE_SEQ.incrementAndGet());
    }

    private static final java.util.concurrent.atomic.AtomicInteger SITE_SEQ = new java.util.concurrent.atomic.AtomicInteger();
    private Long user(Long t, String prefix, Long s, boolean isAdmin) {
        Long u = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (?,?,?,true) RETURNING id",
                Long.class, t, prefix + suffix, new BCryptPasswordEncoder().encode(PASS));
        if (isAdmin) {
            Long role = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin','IT-WO','TENANT') RETURNING id", Long.class, t);
            jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", u, role);
        }
        if (s != null) jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", u, s);
        return u;
    }
    private void context() {
        TenantContext.setTenantId(tenant);
        TenantContext.setUserId(admin);
        TenantContext.setVisibleSiteIds(Set.of(site));
    }
    private String login(String username) {
        return ok(HttpMethod.POST, "/api/auth/login", Map.of("username", username, "password", PASS), null).path("token").asText();
    }
    private long create(String title) {
        return ok(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", title), adminToken).path("id").asLong();
    }
    private void transition(long id, String action, String note, int expected) {
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/transition", Map.of("action", action, "note", note), adminToken, expected);
    }
    private void transitionAs(String token, long id, String action, String note, int expected) {
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/transition", Map.of("action", action, "note", note), token, expected);
    }
    private List<String> actions(long id) {
        return jdbcTemplate.queryForList("SELECT action FROM work_order_event WHERE order_id=? ORDER BY id", String.class, id);
    }
    private String status(long id) {
        return jdbcTemplate.queryForObject("SELECT status FROM work_order WHERE id=?", String.class, id);
    }
    private long countOrders() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE tenant_id=?", Long.class, tenant);
    }
    private long countEvents() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM work_order_event e JOIN work_order w ON e.order_id=w.id WHERE w.tenant_id=?", Long.class, tenant);
    }
    private ResponseEntity<JsonNode> request(HttpMethod method, String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.setBearerAuth(token);
        return restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }
    private JsonNode expect(HttpMethod method, String path, Object body, String token, int expected) {
        ResponseEntity<JsonNode> response = request(method, path, body, token);
        assertEquals(expected, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        assertEquals(expected == 200 ? 0 : expected, response.getBody().path("code").asInt());
        return response.getBody().path("data");
    }
    private JsonNode ok(HttpMethod method, String path, Object body, String token) {
        return expect(method, path, body, token, 200);
    }
}
