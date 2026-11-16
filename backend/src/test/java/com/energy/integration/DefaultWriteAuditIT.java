package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 写请求默认审计契约：未标 @OpLog 的写接口也必须入 sys_operation_log；@NoAudit 豁免的不入；读请求不入。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DefaultWriteAuditIT extends AccessITBase {

    private static final String UNANNOTATED_WRITE = "/api/billing/daily/generate";

    private int logCount(String methodSuffix) {
        // 日志异步落库，调用方用 waitUntil 等待；这里只做计数
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_operation_log WHERE method LIKE ?", Integer.class, "%" + methodSuffix);
        return n == null ? 0 : n;
    }

    @Test
    void writeWithoutOpLogIsAuditedByDefault() throws Exception {
        String token = login("admin", "admin123");
        int before = logCount("BillingController.generateDaily");

        post(UNANNOTATED_WRITE, Map.of("siteId", 999999L, "date", "2026-11-01"), token);

        assertTrue(waitUntil(() -> logCount("BillingController.generateDaily") > before, 5000),
                "未标 @OpLog 的写接口应被默认审计");
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT module, action, username FROM sys_operation_log WHERE method LIKE ? ORDER BY id DESC LIMIT 1",
                "%BillingController.generateDaily");
        assertEquals("admin", row.get("username"));
        assertTrue(String.valueOf(row.get("action")).contains("生成日账单"), "动作应取 Javadoc 首句: " + row);
    }

    @Test
    void readRequestIsNotAudited() throws Exception {
        String token = login("admin", "admin123");
        int before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_operation_log", Integer.class);

        get("/api/sites", token);
        Thread.sleep(500);

        int after = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_operation_log", Integer.class);
        assertEquals(before, after, "GET 不应产生审计记录");
    }

    @Test
    void noAuditEndpointIsExempt() throws Exception {
        int before = logCount("DeviceInstanceController.report");

        restTemplate.exchange("/api/devices/telemetry", HttpMethod.POST,
                new HttpEntity<>(Map.of("sn", "NO-SUCH", "metric", "power", "value", 1)), Map.class);
        Thread.sleep(500);

        assertEquals(before, logCount("DeviceInstanceController.report"), "@NoAudit 接口不应入审计");
    }
}
