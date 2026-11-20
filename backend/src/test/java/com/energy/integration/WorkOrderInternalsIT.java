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
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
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
    @SpyBean private RealtimePushService push;
    private final List<Long> tenants = new ArrayList<>();
    private Long tenant, otherTenant, site, admin, worker, unbound, foreignUser;
    private String adminToken, workerToken, unboundToken, foreignToken, suffix;

    @BeforeEach
    void fixture() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString().replace("-", "");
        tenant = newTenant();
        otherTenant = newTenant();
        site = newSite(tenant);
        Long otherSite = newSite(otherTenant);
        admin = user(tenant, "admin", site, true);
        worker = user(tenant, "worker", site, false);
        unbound = user(tenant, "unbound", null, false);
        foreignUser = user(otherTenant, "foreign", otherSite, true);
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
        assertEquals(2L, countEvents());
    }

    @Test
    void stateMachineRecordsOnlySuccessfulActionsAndAssignIsNotIdempotent() {
        long id = create("状态机");
        transition(id, "resolve", "尚未开始", 409);
        transition(id, "unknown", "未知动作", 400);
        for (int i = 0; i < 2; i++) ok(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", worker), adminToken);
        transition(id, "start", "开始", 200);
        transition(id, "start", "重复开始", 409);
        transition(id, "resolve", " ", 409);
        transition(id, "resolve", "检查完成", 200);
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/assign", Map.of("assigneeId", admin), adminToken, 409);
        transition(id, "close", "验收记录", 200);
        transition(id, "close", "重复关闭", 409);
        transition(id, "start", "不可重开", 409);
        assertEquals("closed", status(id));
        assertEquals("检查完成", jdbcTemplate.queryForObject("SELECT resolve_note FROM work_order WHERE id=?", String.class, id));
        assertNotNull(jdbcTemplate.queryForObject("SELECT finish_time FROM work_order WHERE id=?", Object.class, id));
        assertEquals(List.of("create", "assign", "assign", "start", "resolve", "close"), actions(id));
        JsonNode detail = ok(HttpMethod.GET, "/api/work-orders/" + id, null, adminToken);
        assertEquals(6, detail.path("events").size());
        assertEquals(6L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order_event WHERE order_id=? AND operator_id=?", Long.class, id, admin));
        for (boolean start : List.of(false, true)) {
            long cancelled = create("直接关闭" + start);
            if (start) transition(cancelled, "start", "", 200);
            transition(cancelled, "close", "", 200);
            assertEquals("closed", status(cancelled));
        }
    }

    @Test
    void rolesTenantAndSiteAreSeparateGuards() {
        long id = ok(HttpMethod.POST, "/api/work-orders", Map.of("siteId", site, "title", "权限边界", "assigneeId", worker), adminToken).path("id").asLong();
        ok(HttpMethod.GET, "/api/work-orders/" + id, null, workerToken);
        expect(HttpMethod.POST, "/api/work-orders/" + id + "/transition", Map.of("action", "start"), workerToken, 403);
        expect(HttpMethod.GET, "/api/work-orders/" + id, null, unboundToken, 403);
        assertEquals(0, ok(HttpMethod.GET, "/api/work-orders", null, unboundToken).size());
        expect(HttpMethod.GET, "/api/work-orders/" + id, null, foreignToken, 404);
        expect(HttpMethod.GET, "/api/work-orders/" + Long.MAX_VALUE, null, adminToken, 404);
        assertEquals("open", status(id));
        assertEquals(List.of("create"), actions(id));
    }

    @Test
    void alertConversionDoesNotDeduplicateOrRequireActiveAlert() {
        Long alert = jdbcTemplate.queryForObject("INSERT INTO alert_record(tenant_id,site_id,level,metric,message,status) VALUES (?,?,'warn','soc','SOC偏低','active') RETURNING id", Long.class, tenant, site);
        String url = "/api/work-orders/from-alert/" + alert;
        long first = ok(HttpMethod.POST, url, null, adminToken).path("id").asLong();
        long second = ok(HttpMethod.POST, url, null, adminToken).path("id").asLong();
        assertNotEquals(first, second);
        transition(first, "start", "", 200);
        transition(first, "resolve", "人工处理记录", 200);
        transition(first, "close", "", 200);
        assertEquals("active", jdbcTemplate.queryForObject("SELECT status FROM alert_record WHERE id=?", String.class, alert));
        jdbcTemplate.update("UPDATE alert_record SET status='recovered' WHERE id=?", alert);
        long third = ok(HttpMethod.POST, url, null, adminToken).path("id").asLong();
        assertNotEquals(second, third);
        assertEquals(3L, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE alert_record_id=?", Long.class, alert));
        assertEquals(List.of("create"), actions(third));
        expect(HttpMethod.POST, url, null, foreignToken, 404);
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
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<ResponseEntity<JsonNode>>> results = new ArrayList<>();
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
                jdbcTemplate.queryForObject("SELECT id FROM work_order WHERE id=? FOR UPDATE", Long.class, id);
                for (int i = 0; i < 2; i++) results.add(pool.submit(() -> request(HttpMethod.POST,
                        "/api/work-orders/" + id + "/transition", Map.of("action", "start"), adminToken)));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                int waiting = 0;
                while (System.nanoTime() < deadline) {
                    jdbcTemplate.execute("SELECT pg_stat_clear_snapshot()");
                    waiting = jdbcTemplate.queryForObject("SELECT count(*) FROM pg_stat_activity a WHERE a.pid<>pg_backend_pid() "
                            + "AND a.datname=current_database() AND a.wait_event_type='Lock' AND a.query ILIKE '%UPDATE work_order%' "
                            + "AND EXISTS(SELECT 1 FROM pg_locks l WHERE l.pid=a.pid AND l.relation='work_order'::regclass)", Integer.class);
                    if (waiting == 2) break;
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
                assertEquals(2, waiting, "必须观察到两个真实UPDATE都已读完open并等待行锁");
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
            assertEquals(List.of("create", "start"), actions(id));
            verify(push, times(1)).workOrderChanged(tenant, site, id, "processing", "start");
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "HTTP任务须在fixture清理前退出");
        }
    }

    private Long newTenant() {
        Long t = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, "IT-WO-" + UUID.randomUUID());
        tenants.add(t);
        jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,'workorder','工单',1)", t);
        return t;
    }
    private Long newSite(Long t) {
        return jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id", Long.class, t, "IT-WO-" + suffix);
    }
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
