package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 领域能力引擎回归（V97）：市场清算、总账过账与红字、OTA 下载、
 * 数据质量、多能源、AI 平台与外部系统同步的真实 PG 闭环。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DomainCapabilityEngineIT extends AccessITBase {

    private static final long SITE_ID = 9801L;
    private static final String ADMIN_PASSWORD = "admin123";

    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '能力引擎站点', 'factory', 1, 0)", SITE_ID);
        adminToken = login("admin", ADMIN_PASSWORD);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM data_quality_finding WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM integration_sync_job WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM ota_download_session WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM gl_entry WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM gl_accounting_period WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM gl_account WHERE tenant_id = 1 AND code LIKE 'T9%'");
        jdbcTemplate.update("DELETE FROM market_clearing_result WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM domain_event WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM domain_object WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);
    }

    @Test
    @DisplayName("市场清算：基线、偏差考核与容量补偿落库")
    void marketClearingPersists() {
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("siteId", SITE_ID);
        request.put("period", "2026-11");
        request.put("market", "ISO");
        request.put("product", "frequency");
        request.put("baselineMethod", "simple_average");
        request.put("baselineSamples", List.of(100, 120, 90, 110, 80, 95));
        request.put("scheduledKwh", 100);
        request.put("measuredKwh", 130);
        request.put("deadbandKwh", 20);
        request.put("penaltyCoefficient", 0.5);
        request.put("capacityObligationKw", 100);
        request.put("capacityPricePerKw", 15);
        ResponseEntity<Map> cleared = post("/api/enterprise/market/clearings", request, adminToken);
        assertEquals(0, code(cleared));
        Map<?, ?> data = (Map<?, ?>) cleared.getBody().get("data");
        assertEquals(0, new BigDecimal("5.0000")
                .compareTo(new BigDecimal(String.valueOf(data.get("penaltyAmount")))));
        assertEquals(0, new BigDecimal("1500.0000")
                .compareTo(new BigDecimal(String.valueOf(data.get("capacityPayment")))));
        ResponseEntity<Map> listed = get("/api/enterprise/market/clearings?siteId="
                + SITE_ID + "&period=2026-11", adminToken);
        assertEquals(0, code(listed));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) listed.getBody().get("data");
        assertEquals(1, rows.size());
    }

    @Test
    @DisplayName("总账：借贷平才过账，封账后拒收，红字冲销镜像原分录")
    void ledgerPostingAndReversal() {
        Map<String, Object> account = Map.of(
                "code", "T9001", "name", "测试科目", "accountType", "asset");
        assertEquals(0, code(post("/api/enterprise/finance/accounts", account, adminToken)));
        String openPeriod = "/api/enterprise/finance/periods?siteId=" + SITE_ID + "&period=2026-11";
        assertEquals(0, code(post(openPeriod, Map.of(), adminToken)));

        List<Map<String, Object>> lines = List.of(
                Map.of("accountCode", "T9001", "direction", "debit", "amount", 100),
                Map.of("accountCode", "T9001", "direction", "credit", "amount", 100));
        Map<String, Object> posting = Map.of(
                "siteId", SITE_ID, "period", "2026-11",
                "entryDate", "2026-11-30", "sourceType", "manual", "lines", lines);
        ResponseEntity<Map> posted = post("/api/enterprise/finance/entries", posting, adminToken);
        assertEquals(0, code(posted), String.valueOf(posted.getBody()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) posted.getBody().get("data");
        assertEquals(2, entries.size());
        String entryNo = (String) entries.get(0).get("entryNo");

        List<Map<String, Object>> unbalanced = List.of(
                Map.of("accountCode", "T9001", "direction", "debit", "amount", 100),
                Map.of("accountCode", "T9001", "direction", "credit", "amount", 90));
        Map<String, Object> badPosting = Map.of(
                "siteId", SITE_ID, "period", "2026-11",
                "entryDate", "2026-11-30", "lines", unbalanced);
        assertEquals(400, code(post("/api/enterprise/finance/entries", badPosting, adminToken)));

        String closePeriod = "/api/enterprise/finance/periods/close?siteId="
                + SITE_ID + "&period=2026-11";
        assertEquals(0, code(post(closePeriod, Map.of(), adminToken)));
        assertEquals(409, code(post("/api/enterprise/finance/entries", posting, adminToken)));

        // 决策 A1：已封账账期不允许直接写入红字冲销，必须落入已开启的后续账期
        Map<String, Object> closedReversal = Map.of(
                "siteId", SITE_ID, "period", "2026-11", "entryNo", entryNo,
                "entryDate", "2026-11-30", "reason", "红字发票冲销");
        assertEquals(409, code(post("/api/enterprise/finance/entries/reversal", closedReversal, adminToken)));

        String openNextPeriod = "/api/enterprise/finance/periods?siteId=" + SITE_ID + "&period=2026-12";
        assertEquals(0, code(post(openNextPeriod, Map.of(), adminToken)));
        Map<String, Object> reversalRequest = Map.of(
                "siteId", SITE_ID, "period", "2026-12", "entryNo", entryNo,
                "entryDate", "2026-12-01", "reason", "红字发票冲销");
        ResponseEntity<Map> reversal = post(
                "/api/enterprise/finance/entries/reversal", reversalRequest, adminToken);
        assertEquals(0, code(reversal), String.valueOf(reversal.getBody()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> reversed = (List<Map<String, Object>>) reversal.getBody().get("data");
        assertEquals(2, reversed.size());
        assertEquals("credit", reversed.get(0).get("direction"));
        assertNotNull(reversed.get(0).get("reversalOf"));
    }

    @Test
    @DisplayName("OTA：分片续传、续传位置与哈希校验失败")
    void otaDownloadFlow() {
        Map<String, Object> plan = Map.of(
                "siteId", SITE_ID, "sn", "OTA-SN-1", "firmwareCode", "fw-1",
                "version", "1.0.0", "totalSize", 1000, "chunkSize", 400,
                "checksumSha256", "a".repeat(64));
        ResponseEntity<Map> created = post("/api/enterprise/ota/sessions", plan, adminToken);
        assertEquals(0, code(created));
        Map<?, ?> session = (Map<?, ?>) created.getBody().get("data");
        long sessionId = ((Number) session.get("id")).longValue();

        String chunkPath = "/api/enterprise/ota/sessions/" + sessionId + "/chunks";
        assertEquals(0, code(post(chunkPath, Map.of("offset", 0, "length", 400), adminToken)));
        ResponseEntity<Map> resume = get("/api/enterprise/ota/sessions/"
                + sessionId + "/resume", adminToken);
        assertEquals(0, code(resume));
        Map<?, ?> resumeData = (Map<?, ?>) resume.getBody().get("data");
        assertEquals(400L, ((Number) resumeData.get("resumeOffset")).longValue());

        String verifyPath = "/api/enterprise/ota/sessions/" + sessionId + "/verify";
        assertEquals(409, code(post(verifyPath,
                Map.of("computedSha256", "b".repeat(64)), adminToken)));
        assertEquals("downloading", jdbcTemplate.queryForObject(
                "SELECT status FROM ota_download_session WHERE id = ?", String.class, sessionId));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT failure_reason FROM ota_download_session WHERE id = ?", String.class, sessionId));

        // 旧版曾把下载未完成的会话标为 failed，下一段续传要清掉存量失败原因。
        jdbcTemplate.update("UPDATE ota_download_session SET status = 'failed', failure_reason = '下载未完成' WHERE id = ?",
                sessionId);
        assertEquals(0, code(post(chunkPath, Map.of("offset", 400, "length", 400), adminToken)));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT failure_reason FROM ota_download_session WHERE id = ?", String.class, sessionId));
        assertEquals(0, code(post(chunkPath, Map.of("offset", 800, "length", 200), adminToken)));

        assertEquals(409, code(post(verifyPath, Map.of("computedSha256", "b".repeat(64)), adminToken)));
        assertEquals("failed", jdbcTemplate.queryForObject(
                "SELECT status FROM ota_download_session WHERE id = ?", String.class, sessionId));
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT failure_reason FROM ota_download_session WHERE id = ?", String.class, sessionId).contains("哈希"));

        var validHash = Map.of("computedSha256", "a".repeat(64));
        var wrongHash = Map.of("computedSha256", "b".repeat(64));
        assertEquals(0, code(post(verifyPath, validHash, adminToken)));
        assertEquals(0, code(post(verifyPath, validHash, adminToken)));
        assertEquals(409, code(post(verifyPath, wrongHash, adminToken)));
        assertEquals("verified", jdbcTemplate.queryForObject(
                "SELECT status FROM ota_download_session WHERE id = ?", String.class, sessionId));
        assertEquals(0, code(post("/api/enterprise/ota/sessions/" + sessionId + "/complete", Map.of(), adminToken)));
        assertEquals(409, code(post(verifyPath, wrongHash, adminToken)));
        assertEquals("completed", jdbcTemplate.queryForObject(
                "SELECT status FROM ota_download_session WHERE id = ?", String.class, sessionId));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT failure_reason FROM ota_download_session WHERE id = ?", String.class, sessionId));
    }

    @Test
    @DisplayName("数据质量：异常检测落库并可处置")
    void dataQualityFinding() {
        Map<String, Object> request = Map.of(
                "siteId", SITE_ID, "metric", "powerKw", "kind", "anomaly",
                "history", List.of(100, 102, 98, 101, 99, 100, 500));
        ResponseEntity<Map> detected = post("/api/enterprise/data-quality/findings",
                request, adminToken);
        assertEquals(0, code(detected));
        Map<?, ?> data = (Map<?, ?>) detected.getBody().get("data");
        assertEquals("warn", data.get("severity"));
        long id = ((Number) data.get("id")).longValue();
        String resolvePath = "/api/enterprise/data-quality/findings/" + id
                + "/resolve?status=handled&resolution=已复核";
        assertEquals(0, code(put(resolvePath, Map.of(), adminToken)));
    }

    @Test
    @DisplayName("数据质量：同一小时内重复检测合并为一条发现项")
    void dataQualityFindingIsDeduplicated() {
        Map<String, Object> request = Map.of(
                "siteId", SITE_ID, "metric", "soc", "kind", "anomaly",
                "history", List.of(50, 51, 49, 50, 50, 200));
        assertEquals(0, code(post("/api/enterprise/data-quality/findings", request, adminToken)));
        assertEquals(0, code(post("/api/enterprise/data-quality/findings", request, adminToken)));
        Integer findings = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM data_quality_finding WHERE site_id = ? AND metric = 'soc'",
                Integer.class, SITE_ID);
        assertEquals(1, findings, "同一窗口的重复检测应合并为一条");
    }

    @Test
    @DisplayName("总账：同一科目同方向多行分录可正常过账")
    void ledgerAcceptsSameAccountSameDirectionLines() {
        assertEquals(0, code(post("/api/enterprise/finance/accounts", Map.of(
                "code", "T9002", "name", "测试科目二", "accountType", "asset"), adminToken)));
        assertEquals(0, code(post("/api/enterprise/finance/periods?siteId=" + SITE_ID
                + "&period=2026-12", Map.of(), adminToken)));
        List<Map<String, Object>> lines = List.of(
                Map.of("accountCode", "T9002", "direction", "debit", "amount", 60),
                Map.of("accountCode", "T9002", "direction", "debit", "amount", 40),
                Map.of("accountCode", "T9002", "direction", "credit", "amount", 100));
        Map<String, Object> posting = Map.of(
                "siteId", SITE_ID, "period", "2026-12",
                "entryDate", "2026-12-01", "sourceType", "manual", "lines", lines);
        ResponseEntity<Map> posted = post("/api/enterprise/finance/entries", posting, adminToken);
        assertEquals(0, code(posted), String.valueOf(posted.getBody()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) posted.getBody().get("data");
        assertEquals(3, entries.size());
    }

    @Test
    @DisplayName("市场清算：重复清算覆盖结果并保留历史快照")
    void marketClearingKeepsSupersededSnapshot() {
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("siteId", SITE_ID);
        request.put("period", "2026-10");
        request.put("market", "ISO");
        request.put("product", "reserve");
        request.put("baselineMethod", "simple_average");
        request.put("baselineSamples", List.of(100, 120, 90, 110, 80, 95));
        request.put("scheduledKwh", 100);
        request.put("measuredKwh", 130);
        request.put("deadbandKwh", 20);
        request.put("penaltyCoefficient", 0.5);
        assertEquals(0, code(post("/api/enterprise/market/clearings", request, adminToken)));
        request.put("measuredKwh", 150);
        assertEquals(0, code(post("/api/enterprise/market/clearings", request, adminToken)));
        Integer results = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM market_clearing_result WHERE site_id = ? AND period = '2026-10'",
                Integer.class, SITE_ID);
        assertEquals(1, results, "同周期同品种只保留一条清算结果");
        Integer snapshots = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM domain_event WHERE site_id = ? AND event_type = 'market_clearing'",
                Integer.class, SITE_ID);
        assertEquals(1, snapshots, "被覆盖的口径应留痕为领域事件");
    }

    @Test
    @DisplayName("多能源：焓值、损耗折算与平衡核对")
    void energyBalanceCompute() {
        Map<String, Object> request = Map.of(
                "siteId", SITE_ID, "medium", "steam",
                "temperatureC", 100, "pressureMpa", 1.0,
                "inputEnergy", 1000, "lossPct", 5, "efficiency", 0.9,
                "inputs", Map.of("grid", 1000),
                "outputs", Map.of("load", 980));
        ResponseEntity<Map> computed = post("/api/enterprise/energy/balance", request, adminToken);
        assertEquals(0, code(computed));
        Map<?, ?> data = (Map<?, ?>) computed.getBody().get("data");
        assertTrue(data.containsKey("enthalpy"));
        Map<?, ?> balance = (Map<?, ?>) data.get("balance");
        assertEquals(true, balance.get("balanced"));
    }

    @Test
    @DisplayName("AI 平台：训练状态机、实验分流与漂移监控")
    void aiPlatformCapabilities() {
        Map<String, Object> running = Map.of(
                "siteId", SITE_ID, "featureCode", "F-1",
                "currentState", "queued", "event", "running");
        assertEquals(0, code(post("/api/enterprise/ai/training/transition", running, adminToken)));
        Map<String, Object> illegal = Map.of(
                "siteId", SITE_ID, "featureCode", "F-1",
                "currentState", "queued", "event", "succeeded");
        assertEquals(409, code(post("/api/enterprise/ai/training/transition", illegal, adminToken)));

        Map<String, Object> experiment = Map.of(
                "siteId", SITE_ID, "experimentCode", "EXP-1", "subjectId", "device-1",
                "variants", List.of("A", "B"));
        ResponseEntity<Map> assigned = post("/api/enterprise/ai/experiments/assign",
                experiment, adminToken);
        assertEquals(0, code(assigned));

        Map<String, Object> driftRequest = Map.of(
                "siteId", SITE_ID, "modelVersion", "m1",
                "expected", Map.of("low", 0.5, "high", 0.5),
                "actual", Map.of("low", 0.95, "high", 0.05));
        ResponseEntity<Map> drift = post("/api/enterprise/ai/models/drift",
                driftRequest, adminToken);
        assertEquals(0, code(drift));
        Map<?, ?> driftData = (Map<?, ?>) drift.getBody().get("data");
        assertEquals(true, driftData.get("drifted"));
    }

    @Test
    @DisplayName("外部系统：同步作业幂等、失败退避与回调验签")
    void integrationSyncFlow() {
        Map<String, Object> request = Map.of(
                "siteId", SITE_ID, "systemCode", "erp", "resource", "invoice",
                "idempotencyKey", "K-1", "payload", "{\"a\":1}", "intervalSeconds", 60);
        ResponseEntity<Map> first = post("/api/enterprise/integration/jobs", request, adminToken);
        assertEquals(0, code(first));
        long jobId = ((Number) ((Map<?, ?>) first.getBody().get("data")).get("id")).longValue();
        ResponseEntity<Map> second = post("/api/enterprise/integration/jobs", request, adminToken);
        assertEquals(0, code(second));
        long secondId = ((Number) ((Map<?, ?>) second.getBody().get("data")).get("id")).longValue();
        assertEquals(jobId, secondId);

        String completePath = "/api/enterprise/integration/jobs/" + jobId
                + "/complete?success=false&httpStatus=503";
        ResponseEntity<Map> failed = post(completePath, Map.of(), adminToken);
        assertEquals(0, code(failed));
        assertEquals("pending", ((Map<?, ?>) failed.getBody().get("data")).get("status"));

        Map<String, Object> callback = Map.of(
                "secret", "s3cret", "timestamp", 1_700_000_000L,
                "payload", "{}", "signature", "deadbeef");
        ResponseEntity<Map> verified = post("/api/enterprise/integration/callbacks/verify",
                callback, adminToken);
        assertEquals(0, code(verified));
        assertEquals(false, ((Map<?, ?>) verified.getBody().get("data")).get("valid"));
    }
}
