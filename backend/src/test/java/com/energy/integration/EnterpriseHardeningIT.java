package com.energy.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 企业领域模型与能力引擎（V96–V100）并发安全、事务完整性与超管跨租户反证测试。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EnterpriseHardeningIT extends AccessITBase {

    private static final long TENANT_B = 9850L;
    private static final long ROLE_B = 9850L;
    private static final long USER_B = 9850L;
    private static final long SITE_A = 9851L;
    private static final long SITE_B = 9852L;

    @Autowired
    private ObjectMapper objectMapper;

    private String superAdminToken;
    private String tenantBToken;

    @BeforeEach
    void setUp() {
        clean();
        String encoded = new BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?, '企业加固测试租户B', 1, 0)",
                TENANT_B);
        jdbcTemplate.update(
                "INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                        + "VALUES (?, ?, 'admin', '租户管理员', 'TENANT', 0)",
                ROLE_B, TENANT_B);
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?, ?, 'ent_tenant_b', ?, '租户B管理员', 1, 0)",
                USER_B, TENANT_B, encoded);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", USER_B, ROLE_B);
        jdbcTemplate.update(
                "INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled) "
                        + "VALUES (?, 'admin', '平台管理', 1)", TENANT_B);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '加固站点A', 'factory', 1, 0)", SITE_A);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, ?, '加固站点B', 'factory', 1, 0)", SITE_B, TENANT_B);
        superAdminToken = login("admin", "admin123");
        tenantBToken = login("ent_tenant_b", "pass123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM data_quality_finding WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM integration_sync_job WHERE site_id IN (?, ?) OR tenant_id = ?",
                SITE_A, SITE_B, TENANT_B);
        jdbcTemplate.update("DELETE FROM ota_download_session WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM gl_entry WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM gl_accounting_period WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM gl_account WHERE tenant_id = ? OR (tenant_id = 1 AND code LIKE 'TH%')",
                TENANT_B);
        jdbcTemplate.update("DELETE FROM market_clearing_result WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM domain_event WHERE site_id IN (?, ?) OR tenant_id = ?",
                SITE_A, SITE_B, TENANT_B);
        jdbcTemplate.update("DELETE FROM domain_rule WHERE site_id IN (?, ?) OR (tenant_id = 1 AND code LIKE 'TH-%')",
                SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM domain_relation WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM domain_object WHERE site_id IN (?, ?) OR tenant_id = ?",
                SITE_A, SITE_B, TENANT_B);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", USER_B);
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", TENANT_B);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_B);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", ROLE_B);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", TENANT_B);
    }

    @Test
    @DisplayName("总账并发过账不撞凭证号，并发双冲销仅一次成功")
    void ledgerConcurrentPostingAndDoubleReversal() throws Exception {
        assertEquals(0, code(post("/api/enterprise/finance/accounts",
                Map.of("siteId", SITE_A, "code", "TH901", "name", "并发科目", "accountType", "asset"),
                superAdminToken)));
        assertEquals(0, code(post("/api/enterprise/finance/periods?siteId=" + SITE_A + "&period=2026-10",
                Map.of(), superAdminToken)));
        assertEquals(0, code(post("/api/enterprise/finance/periods?siteId=" + SITE_A + "&period=2026-11",
                Map.of(), superAdminToken)));

        List<Map<String, Object>> lines = List.of(
                Map.of("accountCode", "TH901", "direction", "debit", "amount", 100),
                Map.of("accountCode", "TH901", "direction", "credit", "amount", 100));
        Map<String, Object> posting = Map.of(
                "siteId", SITE_A, "period", "2026-10",
                "entryDate", "2026-10-15", "sourceType", "manual", "lines", lines);

        List<ResponseEntity<Map>> postResults = runConcurrent(4,
                () -> post("/api/enterprise/finance/entries", posting, superAdminToken));
        for (ResponseEntity<Map> resp : postResults) {
            assertEquals(0, code(resp), "并发过账不应撞号: " + resp.getBody());
        }
        Set<String> entryNos = postResults.stream()
                .map(resp -> {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> rows = (List<Map<String, Object>>) resp.getBody().get("data");
                    return String.valueOf(rows.get(0).get("entryNo"));
                })
                .collect(Collectors.toSet());
        assertEquals(4, entryNos.size(), "4 个并发过账请求必须分配 4 个不同凭证号");

        String targetEntryNo = entryNos.iterator().next();
        Map<String, Object> reversal = Map.of(
                "siteId", SITE_A, "period", "2026-11", "entryNo", targetEntryNo,
                "entryDate", "2026-11-01", "reason", "并发红字冲销测试");
        List<ResponseEntity<Map>> reversalResults = runConcurrent(2,
                () -> post("/api/enterprise/finance/entries/reversal", reversal, superAdminToken));
        long okCount = reversalResults.stream().filter(r -> code(r) == 0).count();
        long conflictCount = reversalResults.stream().filter(r -> code(r) == 409).count();
        assertEquals(1, okCount, "并发双冲销必须恰有一次成功: " + reversalResults);
        assertEquals(1, conflictCount, "并发双冲销第二次必须被 409 拒绝");

        Integer reversalVoucherRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM gl_entry WHERE site_id = ? AND source_id = ? AND source_type = 'reversal'",
                Integer.class, SITE_A, targetEntryNo);
        assertEquals(2, reversalVoucherRows, "数据库仅可落库一套镜像冲销分录（借+贷=2行）");
    }

    @Test
    @DisplayName("超管跨租户操作：同科目码、同全局规则、同事件/幂等键与 AI 归属互不串单")
    void superAdminCrossTenantIsolation() {
        // 1. 两租户创建相同科目代码 TH902，超管在站点 B 过账不得抛 TooManyResultsException
        assertEquals(0, code(post("/api/enterprise/finance/accounts",
                Map.of("siteId", SITE_A, "code", "TH902", "name", "A科目", "accountType", "asset"),
                superAdminToken)));
        assertEquals(0, code(post("/api/enterprise/finance/accounts",
                Map.of("siteId", SITE_B, "code", "TH902", "name", "B科目", "accountType", "asset"),
                superAdminToken)));
        // 客户租户非平台超管不得直调纯平台管理面 /api/enterprise/**
        assertEquals(403, code(post("/api/enterprise/finance/accounts",
                Map.of("code", "TH902", "name", "越权科目", "accountType", "asset"),
                tenantBToken)));
        assertEquals(0, code(post("/api/enterprise/finance/periods?siteId=" + SITE_B + "&period=2026-11",
                Map.of(), superAdminToken)));
        ResponseEntity<Map> postedB = post("/api/enterprise/finance/entries", Map.of(
                "siteId", SITE_B, "period", "2026-11", "entryDate", "2026-11-10",
                "lines", List.of(
                        Map.of("accountCode", "TH902", "direction", "debit", "amount", 50),
                        Map.of("accountCode", "TH902", "direction", "credit", "amount", 50))),
                superAdminToken);
        assertEquals(0, code(postedB), "超管跨租户过账不应受他租户同代码科目干扰: " + postedB.getBody());

        // 2. 租户 1 存在 site_id IS NULL 的全局规则，超管评估租户 B 对象时绝不能命中租户 1 的全局规则
        jdbcTemplate.update(
                "INSERT INTO domain_rule (tenant_id, site_id, domain, rule_type, code, name, expression, severity, enabled, version) "
                        + "VALUES (1, NULL, 'asset', 'topology_integrity', 'TH-GLOBAL-R1', '租户1全局规则', "
                        + "'{\"field\":\"operations\",\"exceeds\":1}'::jsonb, 'warn', true, 1)");
        ResponseEntity<Map> objB = post("/api/enterprise/objects", Map.of(
                "siteId", SITE_B, "domain", "asset", "objectType", "breaker",
                "code", "BR-B-1", "name", "租户B断路器",
                "attributes", Map.of("status", "closed", "operations", 500)), superAdminToken);
        assertEquals(0, code(objB));
        long objBId = ((Number) ((Map<?, ?>) objB.getBody().get("data")).get("id")).longValue();
        ResponseEntity<Map> evalB = get("/api/enterprise/rules/evaluate?domain=asset"
                + "&ruleType=topology_integrity&objectId=" + objBId, superAdminToken);
        assertEquals(0, code(evalB));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evalItems = (List<Map<String, Object>>) evalB.getBody().get("data");
        assertFalse(evalItems.stream().anyMatch(item -> "TH-GLOBAL-R1".equals(item.get("code"))),
                "租户1全局规则不得跨租户命中租户B对象");

        // 3. 超管在站点 A 与站点 B 登记同 eventKey 领域事件：各自归属站点所属租户且互不冲突
        assertEquals(0, code(post("/api/enterprise/events", Map.of(
                "siteId", SITE_A, "domain", "market", "eventType", "market_clearing",
                "eventKey", "SHARED-EV-KEY", "payload", Map.of("v", 1)), superAdminToken)));
        ResponseEntity<Map> evB = post("/api/enterprise/events", Map.of(
                "siteId", SITE_B, "domain", "market", "eventType", "market_clearing",
                "eventKey", "SHARED-EV-KEY", "payload", Map.of("v", 2)), superAdminToken);
        assertEquals(0, code(evB));
        assertEquals(TENANT_B, ((Number) ((Map<?, ?>) evB.getBody().get("data")).get("tenantId")).longValue());

        // 4. 超管在站点 B 调 AI 实验分流两次（幂等）与训练状态推进：归属 TENANT_B
        Map<String, Object> expReq = Map.of(
                "siteId", SITE_B, "experimentCode", "EXP-CROSS", "subjectId", "dev-b",
                "variants", List.of("A", "B"));
        assertEquals(0, code(post("/api/enterprise/ai/experiments/assign", expReq, superAdminToken)));
        assertEquals(0, code(post("/api/enterprise/ai/experiments/assign", expReq, superAdminToken)));
        Integer aiTenantEvents = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM domain_event WHERE tenant_id = ? AND site_id = ? AND event_type = 'experiment'",
                Integer.class, TENANT_B, SITE_B);
        assertEquals(1, aiTenantEvents, "超管在站点 B 的 AI 实验分流事件应归属租户 B 且幂等去重");
    }

    @Test
    void ledgerAccountListingPaginatesInsideTheSelectedTenant() {
        jdbcTemplate.update("""
                INSERT INTO gl_account(tenant_id, code, name, account_type, enabled) VALUES
                    (1, 'TH-A', '租户 A 科目', 'asset', TRUE),
                    (?, 'TH-B1', '租户 B 科目一', 'asset', TRUE),
                    (?, 'TH-B2', '租户 B 科目二', 'asset', TRUE),
                    (?, 'TH-B0', '停用科目', 'asset', FALSE)
                """, TENANT_B, TENANT_B, TENANT_B);
        String accounts = "/api/enterprise/finance/accounts?siteId=" + SITE_B + "&size=1";
        for (int page = 1; page <= 3; page++) {
            var response = get(accounts + "&page=" + page, superAdminToken);
            assertEquals(0, code(response));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rows = (List<Map<String, Object>>) response.getBody().get("data");
            assertEquals(page == 3 ? List.of() : List.of("TH-B" + page), rows.stream().map(row -> row.get("code")).toList());
            assertTrue(rows.stream().allMatch(row -> ((Number) row.get("tenantId")).longValue() == TENANT_B));
        }
        assertEquals(403, code(get(accounts, tenantBToken)));
    }

    @Test
    void resolvingFindingPreservesChangesCommittedWhileWaitingForTheRow() throws Exception {
        var response = post("/api/enterprise/data-quality/findings", Map.of(
                "siteId", SITE_B, "metric", "soc", "kind", "anomaly", "history", List.of(10, 11, 9, 10, 100)),
                superAdminToken);
        assertEquals(0, code(response));
        long id = ((Number) ((Map<?, ?>) response.getBody().get("data")).get("id")).longValue();
        try (var pool = Executors.newSingleThreadExecutor();
                var writer = jdbcTemplate.getDataSource().getConnection()) {
            writer.setAutoCommit(false);
            try {
                try (var update = writer.prepareStatement("UPDATE data_quality_finding SET observed_value = 73 WHERE id = ?")) {
                    update.setLong(1, id);
                    assertEquals(1, update.executeUpdate());
                }
                var resolving = pool.submit(() -> put("/api/enterprise/data-quality/findings/" + id
                        + "/resolve?status=handled&resolution=reviewed", Map.of(), superAdminToken));
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).until(() ->
                        jdbcTemplate.queryForObject("""
                                SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'
                                  AND query ILIKE '%data_quality_finding%' AND pid <> pg_backend_pid()
                                """, Integer.class) > 0);
                writer.commit();
                assertEquals(0, code(resolving.get(5, TimeUnit.SECONDS)));
            } finally {
                writer.rollback();
            }
        }
        assertEquals(0, new BigDecimal("73").compareTo(jdbcTemplate.queryForObject(
                "SELECT observed_value FROM data_quality_finding WHERE id = ?", BigDecimal.class, id)));
        assertEquals("handled", jdbcTemplate.queryForObject(
                "SELECT status FROM data_quality_finding WHERE id = ?", String.class, id));
    }

    /**
     * V100 回填后的应用层续号：旧版按行数取号会留下空号（多行凭证），回填把
     * {@code next_entry_seq} 抬到存量最大号；此后经 API 连续过账必须从最大号之后单调续号，
     * 既不与存量撞号、彼此也不重复。
     *
     * <p>存量与回填结果直接落库模拟，不重放 V100 文件：main 版 V100 含
     * {@code LOCK TABLE gl_entry} 与重复冲销预检，面向升级时点，不适合在共享测试库上重跑
     * （升级路径本身由 {@code FinanceLedgerV100BackfillIT} 用独立嵌入式库验证）。</p>
     */
    @Test
    @DisplayName("V100 回填后连续过账：凭证号从存量最大号之后单调续号且互不重复")
    void postingContinuesAfterV100BackfillWithoutCollidingWithLegacyVouchers() {
        String period = "2026-08";
        String account = "TH-V100";
        assertEquals(0, code(post("/api/enterprise/finance/accounts",
                Map.of("siteId", SITE_A, "code", account, "name", "回填科目", "accountType", "asset"),
                superAdminToken)));
        assertEquals(0, code(post("/api/enterprise/finance/periods?siteId=" + SITE_A + "&period=" + period,
                Map.of(), superAdminToken)));
        // 旧版按行数取号：3 张双行凭证 → 号 1/2/3，各自再按行数推进，留下 000001/000003/000005
        String legacyAlgo = "pre-V100-count-rows";
        for (String entryNo : List.of("GL-2026-08-000001", "GL-2026-08-000003", "GL-2026-08-000005")) {
            for (String direction : List.of("debit", "credit")) {
                jdbcTemplate.update("INSERT INTO gl_entry(tenant_id, site_id, period, entry_no, line_no, entry_date, "
                                + "source_type, account_code, direction, amount, tax_amount, currency, fx_rate, base_amount, "
                                + "status, algorithm_version) VALUES (1, ?, ?, ?, ?, DATE '2026-08-10', 'manual', ?, ?, 100, 0, "
                                + "'CNY', 1, 100, 'posted', ?)",
                        SITE_A, period, entryNo, "debit".equals(direction) ? 1 : 2, account, direction, legacyAlgo);
            }
        }
        // V100 回填结果：取凭证号最大数字后缀（只抬升）
        jdbcTemplate.update("UPDATE gl_accounting_period SET next_entry_seq = 5 WHERE site_id = ? AND period = ?",
                SITE_A, period);

        List<Map<String, Object>> lines = List.of(
                Map.of("accountCode", account, "direction", "debit", "amount", 100),
                Map.of("accountCode", account, "direction", "credit", "amount", 100));
        Map<String, Object> posting = Map.of(
                "siteId", SITE_A, "period", period, "entryDate", "2026-08-20",
                "sourceType", "manual", "lines", lines);
        for (int i = 1; i <= 5; i++) {
            ResponseEntity<Map> resp = post("/api/enterprise/finance/entries", posting, superAdminToken);
            assertEquals(0, code(resp), "第 " + i + " 笔过账应成功: " + resp.getBody());
        }

        assertEquals(10L, jdbcTemplate.queryForObject(
                "SELECT next_entry_seq FROM gl_accounting_period WHERE site_id = ? AND period = ?",
                Long.class, SITE_A, period));
        assertEquals(List.of("GL-2026-08-000006", "GL-2026-08-000007", "GL-2026-08-000008",
                        "GL-2026-08-000009", "GL-2026-08-000010"),
                jdbcTemplate.queryForList("SELECT DISTINCT entry_no FROM gl_entry WHERE site_id = ? AND period = ? "
                        + "AND algorithm_version <> ? ORDER BY entry_no", String.class, SITE_A, period, legacyAlgo));
        assertEquals(3L, jdbcTemplate.queryForObject(
                "SELECT count(DISTINCT entry_no) FROM gl_entry WHERE site_id = ? AND period = ? "
                        + "AND algorithm_version = ?", Long.class, SITE_A, period, legacyAlgo),
                "存量凭证不得被过账改写");
    }

    @Test
    @DisplayName("市场清算：多次覆盖清算必须保留被覆盖的旧快照且逐次留痕")
    void marketClearingPreservesOldSnapshotsAcrossMultipleOverwrites() throws Exception {
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("siteId", SITE_B);
        request.put("period", "2026-09");
        request.put("market", "ISO");
        request.put("product", "frequency");
        request.put("baselineMethod", "simple_average");
        request.put("baselineSamples", List.of(100, 100, 100));
        request.put("scheduledKwh", 100);
        request.put("measuredKwh", 130);
        request.put("deadbandKwh", 10);
        request.put("penaltyCoefficient", 1);

        assertEquals(0, code(post("/api/enterprise/market/clearings", request, superAdminToken)));
        request.put("measuredKwh", 160);
        assertEquals(0, code(post("/api/enterprise/market/clearings", request, superAdminToken)));
        request.put("measuredKwh", 190);
        assertEquals(0, code(post("/api/enterprise/market/clearings", request, superAdminToken)));

        List<Map<String, Object>> events = jdbcTemplate.queryForList(
                "SELECT tenant_id, payload::text AS payload FROM domain_event "
                        + "WHERE site_id = ? AND event_type = 'market_clearing' AND outcome = 'superseded' "
                        + "ORDER BY id ASC", SITE_B);
        assertEquals(2, events.size(), "覆盖清算两次必须保留 2 条历史快照事件");
        assertEquals(TENANT_B, ((Number) events.get(0).get("tenant_id")).longValue(),
                "超管覆盖清算留痕事件须归属站点所属租户 B");

        Map<?, ?> firstOld = objectMapper.readValue(String.valueOf(events.get(0).get("payload")), Map.class);
        Map<?, ?> secondOld = objectMapper.readValue(String.valueOf(events.get(1).get("payload")), Map.class);
        assertEquals(0, new BigDecimal("130").compareTo(new BigDecimal(String.valueOf(firstOld.get("measuredKwh")))),
                "第一次被覆盖的快照必须记录旧实测电量 130，而非覆写后的 160");
        assertEquals(0, new BigDecimal("160").compareTo(new BigDecimal(String.valueOf(secondOld.get("measuredKwh")))),
                "第二次被覆盖的快照必须记录旧实测电量 160，而非覆写后的 190");
    }

    @Test
    @DisplayName("外部同步作业并发幂等创建不触发 PG 25P02，进入终态后禁止回写")
    void integrationSyncConcurrentIdempotencyAndTerminalGuard() throws Exception {
        Map<String, Object> reqA = Map.of(
                "siteId", SITE_A, "systemCode", "erp", "resource", "bill",
                "idempotencyKey", "CONC-K1", "payload", "{\"id\":1}", "intervalSeconds", 60);
        List<ResponseEntity<Map>> created = runConcurrent(4,
                () -> post("/api/enterprise/integration/jobs", reqA, superAdminToken));
        for (ResponseEntity<Map> resp : created) {
            assertEquals(0, code(resp), "并发幂等建单必须全部返回 0: " + resp.getBody());
        }
        Set<Long> jobIds = created.stream()
                .map(resp -> ((Number) ((Map<?, ?>) resp.getBody().get("data")).get("id")).longValue())
                .collect(Collectors.toSet());
        assertEquals(1, jobIds.size(), "并发相同幂等键必须复用同一个作业 ID");
        long jobId = jobIds.iterator().next();

        // 租户 B 使用同一 idempotencyKey 必须独立建单，互不串单
        ResponseEntity<Map> jobB = post("/api/enterprise/integration/jobs", Map.of(
                "siteId", SITE_B, "systemCode", "erp", "resource", "bill",
                "idempotencyKey", "CONC-K1", "payload", "{\"id\":2}", "intervalSeconds", 60),
                superAdminToken);
        assertEquals(0, code(jobB));
        long jobBId = ((Number) ((Map<?, ?>) jobB.getBody().get("data")).get("id")).longValue();
        assertTrue(jobBId != jobId, "不同租户同幂等键不得复用同一作业");

        assertEquals(0, code(post("/api/enterprise/integration/jobs/" + jobId
                + "/complete?success=true&httpStatus=200", Map.of(), superAdminToken)));
        assertEquals(409, code(post("/api/enterprise/integration/jobs/" + jobId
                + "/complete?success=false&httpStatus=503", Map.of(), superAdminToken)),
                "终态同步作业不得被回写为 pending");
    }

    private <T> List<T> runConcurrent(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                assertTrue(go.await(10, TimeUnit.SECONDS));
                return task.call();
            }));
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        go.countDown();
        List<T> results = new ArrayList<>(threads);
        try {
            for (Future<T> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        return results;
    }
}
