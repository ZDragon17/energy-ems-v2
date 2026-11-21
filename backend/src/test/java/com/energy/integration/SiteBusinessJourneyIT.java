package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.device.service.TelemetryBuffer;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第9站：同一客户、同一工商储站，验证跨角色业务交接。
 * 只用 SQL 创建一次性平台身份、模拟历史月计量和精确清理；客户/资产/运营操作走真实 HTTP。
 * 不代表真设备投运、设备策略执行或收付款验收。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false", "energy.redis-state-ttl-seconds=60",
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteBusinessJourneyIT extends AbstractIT {
    @Autowired private TelemetryBuffer buffer;
    @Autowired private StringRedisTemplate redis;

    private static final String INITIAL_PASS = "journey-initial-pass";
    private static final String PASS = "journey-changed-pass";
    private static final LocalDate MONTH_START = LocalDate.of(2026, 5, 1);
    private Long platformUserId, tenantId, siteId;
    private String suffix, platformToken, adminToken, adminUsername;
    private final List<String> serials = new ArrayList<>();

    @BeforeEach
    void openCustomer() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString();
        String platformUsername = "journey-platform-" + suffix;
        platformUserId = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (1,?,?,true) RETURNING id",
                Long.class, platformUsername, new BCryptPasswordEncoder().encode(PASS));
        Long platformRole = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_role WHERE code='SUPER_ADMIN' AND deleted=0 ORDER BY id LIMIT 1", Long.class);
        jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", platformUserId, platformRole);
        platformToken = login(platformUsername, PASS);
        adminUsername = "journey-customer-" + suffix;
        tenantId = ok(HttpMethod.POST, "/api/tenants", Map.of(
                "name", "业务走查客户-" + suffix, "username", adminUsername, "password", INITIAL_PASS,
                "modules", List.of("storage", "revenue", "workorder", "reports"),
                "expiry", LocalDate.now().plusYears(1).toString()), platformToken).asLong();
        assertTrue(tenantId > 0);
        adminToken = login(adminUsername, INITIAL_PASS);
        ok(HttpMethod.POST, "/api/auth/password", Map.of("oldPassword", INITIAL_PASS, "newPassword", PASS), adminToken);
        expect(HttpMethod.GET, "/api/sites", null, adminToken, 401);
        adminToken = login(adminUsername, PASS);
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        buffer.flush();
        if (tenantId != null) {
            List<Long> users = jdbcTemplate.queryForList("SELECT id FROM sys_user WHERE tenant_id=?", Long.class, tenantId);
            for (Long id : users) StpUtil.logout(id);
            for (Long id : jdbcTemplate.queryForList("SELECT id FROM alert_rule WHERE tenant_id=?", Long.class, tenantId)) {
                redis.delete("alert:silence:" + id);
            }
            for (String sn : serials) {
                redis.delete("device:state:" + sn);
                jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn=?", sn);
            }
            jdbcTemplate.update("DELETE FROM work_order_event WHERE order_id IN (SELECT id FROM work_order WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM work_order WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM alert_record WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM alert_rule WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM strategy_evaluation WHERE strategy_id IN (SELECT id FROM dispatch_strategy WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM dispatch_strategy WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM report_template WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM device_api_key WHERE device_id IN (SELECT id FROM device_instance WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id IN (SELECT id FROM device_instance WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM device_instance WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM bill_item WHERE bill_type='daily' AND bill_id IN (SELECT id FROM bill_daily WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM bill_item WHERE bill_type='monthly' AND bill_id IN (SELECT id FROM bill_monthly WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM bill_daily WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM bill_monthly WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM billing_job WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM tariff_version_snapshot WHERE site_id IN (SELECT id FROM site WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM revenue_daily WHERE site_id IN (SELECT id FROM site WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM tariff_demand WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM tariff_scheme WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM user_site WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM sys_role_menu WHERE role_id IN (SELECT id FROM sys_role WHERE tenant_id=?)", tenantId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_role WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM site WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id=?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id=?", tenantId);
        }
        if (platformUserId != null) {
            StpUtil.logout(platformUserId);
            jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id=?", platformUserId);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id=?", platformUserId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id=?", platformUserId);
        }
        TenantContext.clear();
    }

    @Test
    void editingDisabledSiteMustNotReenableItWithoutExplicitStatus() {
        siteId = ok(HttpMethod.POST, "/api/sites", Map.of("name", "停用站-" + suffix,
                "type", "factory", "status", 0), adminToken).asLong();
        ok(HttpMethod.PUT, "/api/sites/" + siteId, Map.of("name", "已改名-" + suffix,
                "type", "factory"), adminToken);
        assertEquals(0, jdbcTemplate.queryForObject("SELECT status FROM site WHERE id=?", Integer.class, siteId));
        ok(HttpMethod.PUT, "/api/sites/" + siteId, Map.of("name", "已改名-" + suffix,
                "type", "factory", "status", 1), adminToken);
        assertEquals(1, jdbcTemplate.queryForObject("SELECT status FROM site WHERE id=?", Integer.class, siteId));
    }

    @Test
    void oneCustomerHandsOffFromOpeningToMonthlyDelivery() throws Exception {
        // 平台已在 beforeEach 创建客户；此后由客户身份建设本站，不借用平台越权贯穿。
        expect(HttpMethod.POST, "/api/tenants", Map.of("name", "不可创建客户"), adminToken, 403);
        siteId = ok(HttpMethod.POST, "/api/sites", Map.of("name", "工商储站-" + suffix,
                "type", "factory", "capacityKw", 100, "storagePowerKw", 100,
                "transformerKva", 250), adminToken).asLong();
        assertEquals(1, jdbcTemplate.queryForObject("SELECT status FROM site WHERE id=?", Integer.class, siteId));
        assertEquals(tenantId, jdbcTemplate.queryForObject("SELECT tenant_id FROM site WHERE id=?", Long.class, siteId));
        Long meterId = device("meter"), pcsId = device("pcs");
        String meterSn = serials.get(0), pcsSn = serials.get(1);
        assertEquals("offline", jdbcTemplate.queryForObject("SELECT status FROM device_instance WHERE id=?", String.class, pcsId));
        configureTariff();

        // 基础配置完成后仍须用新鲜计量样本证明数据路径。
        JsonNode readiness = ok(HttpMethod.GET, "/api/dashboard/site-readiness?siteId=" + siteId, null, adminToken);
        assertFalse(readiness.path("ready").asBoolean(), readiness.toString());
        assertTrue(readiness.path("field").isMissingNode() || readiness.path("field").isNull());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM device_telemetry WHERE device_sn IN (?,?)",
                Integer.class, meterSn, pcsSn));
        String pcsKey = ok(HttpMethod.POST, "/api/device-auth/devices/" + pcsId + "/keys", null, adminToken).path("key").asText();
        assertFalse(pcsKey.isBlank());
        expect(HttpMethod.POST, "/api/devices/telemetry", Map.of("sn", pcsSn, "metric", "soc", "value", 50), adminToken, 401);
        LocalDateTime frameTime = LocalDateTime.now().minusMinutes(1).withNano(0);
        report(pcsSn, "soc", 50, frameTime, pcsKey);
        buffer.flush();
        assertEquals("online", jdbcTemplate.queryForObject("SELECT status FROM device_instance WHERE id=?", String.class, pcsId));
        assertNotNull(jdbcTemplate.queryForObject("SELECT last_heartbeat FROM device_instance WHERE id=?", Timestamp.class, pcsId));
        assertEquals(50, ok(HttpMethod.GET, "/api/devices/" + pcsId + "/state", null, adminToken).path("soc").asInt());

        // 普通处理人由客户创建，先拒绝未绑定站点读取，再显式交接本站权限并重登。
        String workerUsername = "journey-worker-" + suffix;
        ok(HttpMethod.POST, "/api/org/users", Map.of("username", workerUsername, "password", PASS, "nickname", "现场处理人"), adminToken);
        JsonNode users = ok(HttpMethod.GET, "/api/org/users?username=" + workerUsername + "&pageSize=100", null, adminToken);
        Long workerId = null;
        for (JsonNode user : users.path("records")) {
            if (workerUsername.equals(user.path("username").asText())) workerId = user.path("id").asLong();
        }
        assertNotNull(workerId);
        String workerToken = login(workerUsername, PASS);
        expect(HttpMethod.GET, "/api/devices/" + pcsId + "/state", null, workerToken, 403);
        ok(HttpMethod.POST, "/api/users/" + workerId + "/sites", Map.of("siteIds", List.of(siteId)), adminToken);
        expect(HttpMethod.GET, "/api/devices/" + pcsId + "/state", null, workerToken, 401);
        workerToken = login(workerUsername, PASS);
        ok(HttpMethod.GET, "/api/devices/" + pcsId + "/state", null, workerToken);

        ok(HttpMethod.PUT, "/api/devices/strategy", Map.of("deviceId", pcsId, "mode", "STANDARD_ARBITRAGE"), adminToken);
        JsonNode strategy = ok(HttpMethod.GET, "/api/devices/" + pcsId + "/strategy", null, adminToken);
        assertEquals("STANDARD_ARBITRAGE", strategy.path("mode").asText());
        assertEquals("active", jdbcTemplate.queryForObject("SELECT status FROM dispatch_strategy WHERE site_id=?", String.class, siteId));
        expect(HttpMethod.PUT, "/api/devices/strategy", Map.of("deviceId", pcsId, "mode", "CHARGE_FIRST"), workerToken, 403);

        ok(HttpMethod.POST, "/api/alert/rules", Map.of("siteId", siteId, "deviceId", pcsId,
                "metric", "temperature", "op", "gt", "threshold", 80, "level", "urgent"), adminToken);
        report(pcsSn, "temperature", 90, frameTime.plusSeconds(1), pcsKey);
        buffer.flush();
        Long alertId = jdbcTemplate.queryForObject("SELECT id FROM alert_record WHERE tenant_id=? AND device_id=?", Long.class, tenantId, pcsId);
        assertEquals("ack", ok(HttpMethod.POST, "/api/alert/records/" + alertId + "/ack", null, adminToken).path("status").asText());
        JsonNode order = ok(HttpMethod.POST, "/api/work-orders/from-alert/" + alertId,
                Map.of("title", "本站PCS温度异常", "priority", "high"), adminToken);
        Long orderId = order.path("id").asLong();
        assertEquals(siteId.longValue(), order.path("siteId").asLong());
        assertEquals(alertId.longValue(), order.path("alertRecordId").asLong());
        ok(HttpMethod.POST, "/api/work-orders/" + orderId + "/assign", Map.of("assigneeId", workerId), adminToken);
        ok(HttpMethod.GET, "/api/work-orders/" + orderId, null, workerToken);
        // 指派处理人（普通用户）自行开工并提交处理说明；管理员不再代录
        assertEquals("processing", ok(HttpMethod.POST, "/api/work-orders/" + orderId + "/transition",
                Map.of("action", "start", "note", "处理人开工"), workerToken).path("status").asText());
        assertEquals("resolved", ok(HttpMethod.POST, "/api/work-orders/" + orderId + "/transition",
                Map.of("action", "resolve", "note", "现场完成处理，待遥测核验"), workerToken).path("status").asText());
        assertEquals("ack", jdbcTemplate.queryForObject("SELECT status FROM alert_record WHERE id=?", String.class, alertId),
                "工单解决并不恢复告警");
        report(pcsSn, "temperature", 30, frameTime.plusSeconds(2), pcsKey);
        buffer.flush();
        assertEquals(30, ok(HttpMethod.GET, "/api/devices/" + pcsId + "/state", null, adminToken).path("temperature").asInt());
        assertEquals("recovered", jdbcTemplate.queryForObject("SELECT status FROM alert_record WHERE id=?", String.class, alertId));
        assertNotNull(jdbcTemplate.queryForObject("SELECT recover_time FROM alert_record WHERE id=?", Timestamp.class, alertId));
        assertEquals(frameTime.plusSeconds(2), jdbcTemplate.queryForObject(
                "SELECT time FROM device_telemetry WHERE device_sn=? AND metric='temperature' AND value=30", Timestamp.class, pcsSn).toLocalDateTime());
        // 独立验收（管理员专属）：须填验收说明，且验收人（admin）不同于最终处理人（worker）
        expect(HttpMethod.POST, "/api/work-orders/" + orderId + "/transition", Map.of("action", "close", "note", " "), adminToken, 409);
        assertEquals("closed", transition(orderId, "close", "遥测已回落至30，验收通过").path("status").asText());
        JsonNode detail = ok(HttpMethod.GET, "/api/work-orders/" + orderId, null, adminToken);
        assertEquals("closed", detail.path("order").path("status").asText());
        assertEquals(5, detail.path("events").size());

        // 账单前先证明缺计量不能交付，再补模拟历史月；不是全月真实硬件运行。
        expect(HttpMethod.POST, "/api/billing/monthly/generate", Map.of("siteId", siteId, "yyyyMM", "2026-05"), adminToken, 422);
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM bill_monthly WHERE site_id=?", Integer.class, siteId));
        seedHistoricalMonth(meterSn, pcsSn);
        // 第1轮失败须显式新轮次，不能把复用失败任务误当成功。
        ok(HttpMethod.POST, "/api/billing/monthly/generate", Map.of("siteId", siteId, "yyyyMM", "2026-05", "billVersion", 2), adminToken);
        JsonNode monthBills = ok(HttpMethod.GET, "/api/billing/monthly?siteId=" + siteId + "&year=2026", null, adminToken);
        assertEquals(1, monthBills.size());
        JsonNode month = monthBills.get(0);
        money("7440", month.path("kwh"));
        money("3596", month.path("energyFee"));
        money("0", month.path("demandFee"));
        money("3596", month.path("totalFee"));
        assertEquals("generated", month.path("status").asText());
        assertEquals(31, jdbcTemplate.queryForObject("SELECT count(*) FROM bill_daily WHERE site_id=? AND status='active'", Integer.class, siteId));
        ok(HttpMethod.POST, "/api/billing/monthly/generate", Map.of("siteId", siteId, "yyyyMM", "2026-05", "billVersion", 2), adminToken);
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM bill_monthly WHERE site_id=?", Integer.class, siteId));

        BigDecimal arbitrage = BigDecimal.ZERO;
        for (LocalDate day = MONTH_START; day.isBefore(MONTH_START.plusMonths(1)); day = day.plusDays(1)) {
            JsonNode daily = ok(HttpMethod.POST, "/api/revenue/daily/calculate", Map.of("siteId", siteId, "date", day.toString()), adminToken);
            money("6", daily.path("arbitrageFee")); // 8kWh×1.00 - 10kWh×0.20
            arbitrage = arbitrage.add(daily.path("arbitrageFee").decimalValue());
        }
        assertEquals(0, new BigDecimal("186").compareTo(arbitrage));
        JsonNode revenues = ok(HttpMethod.GET, "/api/revenue/daily?siteId=" + siteId + "&start=2026-05-01&end=2026-05-31&size=100", null, adminToken);
        assertEquals(31, revenues.path("records").size());

        JsonNode template = ok(HttpMethod.POST, "/api/reports/templates", Map.of("siteId", siteId,
                "name", "本站月度运行复核", "granularity", "day", "enabled", 1,
                "rowsJson", "[{\"ref\":\"soc\",\"label\":\"SOC\",\"agg\":\"AVG\"}]"), adminToken);
        String reportPath = "/api/reports/" + template.path("id").asLong();
        String range = "?siteId=" + siteId + "&start=2026-05-01&end=2026-06-01";
        JsonNode preview = ok(HttpMethod.GET, reportPath + "/preview" + range, null, adminToken);
        assertEquals(31, preview.path("columns").size());
        assertEquals(31, preview.path("rows").get(0).path("values").size());
        for (JsonNode value : preview.path("rows").get(0).path("values")) money("50", value);
        assertTrue(preview.path("note").asText().contains("非财务结算口径"));
        List<String> billCells = spreadsheet("/api/billing/export/monthly?siteId=" + siteId + "&year=2026");
        assertTrue(billCells.contains("2026-05"), billCells.toString());
        assertTrue(billCells.stream().anyMatch(s -> numericEquals(s, "7440")), billCells.toString());
        assertTrue(billCells.stream().anyMatch(s -> numericEquals(s, "3596")), billCells.toString());
        List<String> reportCells = spreadsheet(reportPath + "/export" + range);
        assertTrue(reportCells.contains("SOC(均值)"), reportCells.toString());
        assertEquals(31, reportCells.stream().filter(s -> numericEquals(s, "50")).count());
    }

    private Long device(String category) {
        JsonNode products = ok(HttpMethod.GET, "/api/devices/products/category/" + category, null, adminToken);
        assertTrue(products.isArray() && !products.isEmpty(), "平台须已有对应共享模板");
        String sn = "IT-JOURNEY-" + category + "-" + suffix;
        serials.add(sn);
        return ok(HttpMethod.POST, "/api/devices", Map.of("siteId", siteId, "productId", products.get(0).path("id").asLong(),
                "sn", sn, "name", category, "protocol", "mqtt"), adminToken).path("id").asLong();
    }

    private void configureTariff() {
        Long schemeId = ok(HttpMethod.POST, "/api/tariff/schemes", Map.of("siteId", siteId,
                "name", "本站分时电价", "mode", "tou", "effectiveDate", "2026-01-01"), adminToken).path("id").asLong();
        String[][] periods = {{"valley", "00:00", "08:00", "0.20"}, {"peak", "08:00", "12:00", "1.00"},
                {"flat", "12:00", "23:59:59", "0.50"}};
        for (String[] p : periods) ok(HttpMethod.POST, "/api/tariff/schemes/" + schemeId + "/periods",
                Map.of("periodType", p[0], "startTime", p[1], "endTime", p[2], "price", new BigDecimal(p[3])), adminToken);
    }

    private void report(String sn, String metric, int value, LocalDateTime time, String key) {
        ok(HttpMethod.POST, "/api/devices/telemetry", Map.of("sn", sn, "metric", metric, "value", value, "ts", time.toString()), key);
    }

    private JsonNode transition(Long id, String action, String note) {
        Map<String, String> body = new HashMap<>();
        body.put("action", action);
        if (note != null) body.put("note", note);
        return ok(HttpMethod.POST, "/api/work-orders/" + id + "/transition", body, adminToken);
    }

    private void seedHistoricalMonth(String meterSn, String pcsSn) {
        List<Object[]> rows = new ArrayList<>();
        int hour = 0;
        LocalDateTime end = MONTH_START.plusMonths(1).atStartOfDay();
        for (LocalDateTime t = MONTH_START.atStartOfDay(); !t.isAfter(end); t = t.plusHours(1), hour++) {
            rows.add(new Object[]{Timestamp.valueOf(t), meterSn, "importKwh", new BigDecimal(100 + 10 * hour)});
            rows.add(new Object[]{Timestamp.valueOf(t), meterSn, "activePower", new BigDecimal("10")});
            if (t.isBefore(end)) rows.add(new Object[]{Timestamp.valueOf(t), pcsSn, "soc", new BigDecimal("50")});
        }
        for (LocalDate d = MONTH_START; d.isBefore(MONTH_START.plusMonths(1)); d = d.plusDays(1)) {
            rows.add(new Object[]{Timestamp.valueOf(d.atTime(2, 0)), pcsSn, "chargeKwh", new BigDecimal("10")});
            rows.add(new Object[]{Timestamp.valueOf(d.atTime(10, 0)), pcsSn, "dischargeKwh", new BigDecimal("8")});
        }
        jdbcTemplate.batchUpdate("INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (?,?,?,?)", rows);
        // Zonky 使用 PG 物化视图兜底；显式刷新模拟后台聚合周期，避免历史报表读取未刷新的视图。
        jdbcTemplate.execute("SELECT refresh_telemetry_aggs()");
    }

    private List<String> spreadsheet(String path) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(adminToken);
        ResponseEntity<byte[]> response = restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        List<String> cells = new ArrayList<>();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(response.getBody()))) {
            Sheet sheet = workbook.getSheetAt(0);
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            sheet.forEach(row -> row.forEach(cell -> cells.add(formatter.formatCellValue(cell))));
        }
        return cells;
    }

    private static boolean numericEquals(String actual, String expected) {
        try { return new BigDecimal(actual).compareTo(new BigDecimal(expected)) == 0; }
        catch (NumberFormatException e) { return false; }
    }

    private static void money(String expected, JsonNode actual) {
        assertTrue(actual.isNumber(), actual.toString());
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), actual.toString());
    }

    private String login(String username, String password) {
        String token = ok(HttpMethod.POST, "/api/auth/login", Map.of("username", username, "password", password), null)
                .path("token").asText();
        assertFalse(token.isBlank());
        return token;
    }

    private JsonNode ok(HttpMethod method, String path, Object body, String token) {
        return expect(method, path, body, token, 200);
    }

    private JsonNode expect(HttpMethod method, String path, Object body, String token, int status) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.setBearerAuth(token);
        ResponseEntity<JsonNode> response = restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(status, response.getStatusCode().value(), path + ": " + response.getBody());
        assertNotNull(response.getBody());
        assertEquals(status == 200 ? 0 : status, response.getBody().path("code").asInt(), path + ": " + response.getBody());
        return response.getBody().path("data");
    }
}
