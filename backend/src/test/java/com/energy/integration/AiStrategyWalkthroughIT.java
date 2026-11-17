package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 7 站走查：策略下发（版本/退位/并发/权限）与预测、调度建议（真实遥测 + 费率方案）的端到端验证。
 * 全部经真实 HTTP；遥测直接 JDBC 造数（预测只读 device_telemetry，不依赖上报链路）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false", "energy.ai.llm.base-url="
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AiStrategyWalkthroughIT extends AbstractIT {

    private static final String PASS = "walkthrough-pass";

    private static final class Tenant {
        Long tenantId, roleId;
        final List<Long> sites = new ArrayList<>();
        final List<Long> users = new ArrayList<>();
        final List<String> serials = new ArrayList<>();
        String suffix, adminToken;
    }

    private final List<Tenant> tenants = new ArrayList<>();
    private Tenant t1;
    private Long siteId, deviceId, schemeId;
    private String sn;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        t1 = newTenant(1);
        siteId = t1.sites.get(0);
        jdbcTemplate.update("UPDATE site SET storage_power_kw = 100 WHERE id = ?", siteId);
        sn = "IT-AI-" + t1.suffix;
        deviceId = createDevice(t1, siteId, sn);
        schemeId = jdbcTemplate.queryForObject("INSERT INTO tariff_scheme (tenant_id, site_id, name, mode, effective_date) "
                + "VALUES (?, ?, 'IT-AI 分时', 'tou', DATE '2020-01-01') RETURNING id", Long.class, t1.tenantId, siteId);
        touPeriods(schemeId, "0.30", "0.70", "1.10");
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        for (Tenant t : tenants) {
            for (Long userId : t.users) StpUtil.logout(userId);
            jdbcTemplate.update("DELETE FROM strategy_evaluation WHERE strategy_id IN "
                    + "(SELECT id FROM dispatch_strategy WHERE tenant_id = ?)", t.tenantId);
            jdbcTemplate.update("DELETE FROM dispatch_strategy WHERE tenant_id = ?", t.tenantId);
            jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE tenant_id = ?)", t.tenantId);
            jdbcTemplate.update("DELETE FROM tariff_scheme WHERE tenant_id = ?", t.tenantId);
            for (String serial : t.serials) {
                jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", serial);
                jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id IN (SELECT id FROM device_instance WHERE sn = ?)", serial);
                jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", serial);
            }
            for (Long userId : t.users) {
                jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
            }
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", t.roleId);
            for (Long s : t.sites) jdbcTemplate.update("DELETE FROM site WHERE id = ?", s);
            jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", t.tenantId);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", t.tenantId);
        }
    }

    @Test
    void dispatchPublishesFullyAndRetiresPreviousVersion() {
        data(request(HttpMethod.PUT, "/api/devices/strategy", dispatchBody(deviceId, "STANDARD_ARBITRAGE"), t1.adminToken), 200);
        assertEquals(List.of("active"), statuses());
        assertEquals(100, jdbcTemplate.queryForObject(
                "SELECT canary_pct FROM dispatch_strategy WHERE site_id = ?", Integer.class, siteId));

        JsonNode current = data(request(HttpMethod.GET, "/api/devices/" + deviceId + "/strategy", null, t1.adminToken), 200);
        assertEquals("STANDARD_ARBITRAGE", current.path("mode").asText());
        assertEquals(1, current.path("versionNo").asInt());

        data(request(HttpMethod.PUT, "/api/devices/strategy", dispatchBody(deviceId, "CHARGE_FIRST"), t1.adminToken), 200);
        assertEquals(List.of("retired", "active"), statuses(), "新版本全量发布，旧 active 自动退位");
        current = data(request(HttpMethod.GET, "/api/devices/" + deviceId + "/strategy", null, t1.adminToken), 200);
        assertEquals("CHARGE_FIRST", current.path("mode").asText());
        assertEquals(2, current.path("versionNo").asInt());

        assertEquals(0, data(request(HttpMethod.GET, "/api/devices/" + deviceId + "/strategy/evaluations", null, t1.adminToken), 200).size());
    }

    @Test
    void dispatchRejectsUnknownModeForeignDeviceAndNonAdmin() {
        Tenant t2 = newTenant(1);
        Long foreignDevice = createDevice(t2, t2.sites.get(0), "IT-AI-OTHER-" + t2.suffix);
        Long opsId = createUser(t1, "ops-");
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", opsId, siteId);
        String ops = login("ops-" + t1.suffix);

        data(request(HttpMethod.PUT, "/api/devices/strategy", dispatchBody(deviceId, "NO_SUCH_MODE"), t1.adminToken), 400);
        data(request(HttpMethod.PUT, "/api/devices/strategy", dispatchBody(foreignDevice, "STANDARD_ARBITRAGE"), t1.adminToken), 404);
        data(request(HttpMethod.PUT, "/api/devices/strategy", dispatchBody(deviceId, "STANDARD_ARBITRAGE"), ops), 403);
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM dispatch_strategy WHERE site_id IN (?, ?)", Long.class, siteId, t2.sites.get(0)));

        data(request(HttpMethod.GET, "/api/devices/" + foreignDevice + "/strategy", null, t1.adminToken), 404);
        data(request(HttpMethod.POST, "/api/ai/insight?siteId=" + siteId, null, ops), 403);
    }

    @Test
    void concurrentDispatchNeverReturnsServerErrorOrLeavesTwoActive() throws Exception {
        int threads = 6;
        String[] modes = {"STANDARD_ARBITRAGE", "CHARGE_FIRST", "BACKUP_POWER"};
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String mode = modes[i % modes.length];
            Callable<Integer> call = () -> {
                go.await();
                return request(HttpMethod.PUT, "/api/devices/strategy", dispatchBody(deviceId, mode), t1.adminToken)
                        .getStatusCode().value();
            };
            futures.add(pool.submit(call));
        }
        go.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : futures) codes.add(f.get());
        pool.shutdown();

        assertTrue(codes.stream().allMatch(c -> c == 200 || c == 409), "并发下发只允许成功或 409，实际: " + codes);
        assertTrue(codes.contains(200), "至少一个成功: " + codes);
        assertEquals(1L, statuses().stream().filter("active"::equals).count(), "同站点至多一个 active");
        assertEquals(Long.valueOf(codes.stream().filter(c -> c == 200).count()), jdbcTemplate.queryForObject(
                "SELECT count(*) FROM dispatch_strategy WHERE site_id = ?", Long.class, siteId), "成功次数 = 落库版本数");
    }

    @Test
    void recommendDerivesPlanFromTariffAndCapsDischargeByForecastNetLoad() {
        seedLoad(100);
        JsonNode load = data(request(HttpMethod.GET, "/api/ai/load-forecast?siteId=" + siteId, null, t1.adminToken), 200);
        assertEquals(24, load.path("points").size());
        assertEquals(100.0, load.path("points").get(12).path("value").asDouble(), 0.05);
        assertFalse(load.path("basis").asText().isBlank());

        JsonNode rec = data(request(HttpMethod.GET, "/api/ai/dispatch/recommend?siteId=" + siteId, null, t1.adminToken), 200);
        assertEquals(List.of(0, 1, 2, 3), hours(rec.path("chargePlan")), "谷段 00-04 充电");
        assertEquals(List.of(10, 11, 12, 13), hours(rec.path("dischargePlan")), "峰段 10-14 放电");
        assertEquals(80.0, rec.path("chargePlan").get(0).path("value").asDouble(), 0.01, "额定 100kW × 80%");
        assertEquals(70.0, rec.path("dischargePlan").get(0).path("value").asDouble(), 0.01, "净负荷 100 ≥ 70，不封顶");
        assertEquals(224.0, rec.path("expectedArbitrage").asDouble(), 0.05, "70kW×4h×(1.10−0.30)");

        seedLoad(30);
        rec = data(request(HttpMethod.GET, "/api/ai/dispatch/recommend?siteId=" + siteId, null, t1.adminToken), 200);
        assertEquals(30.0, rec.path("dischargePlan").get(0).path("value").asDouble(), 0.05, "净负荷 30 封顶放电，避免倒送");
        assertEquals(96.0, rec.path("expectedArbitrage").asDouble(), 0.05, "30kW×4h×0.80");
    }

    @Test
    void flatTariffYieldsEmptyRecommendationInsteadOfChargingAndDischargingAllDay() {
        seedLoad(100);
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id = ?", schemeId);
        jdbcTemplate.update("INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                + "(?, 'flat', '00:00', '12:00', 0.70), (?, 'flat', '12:00', '00:00', 0.70)", schemeId, schemeId);

        JsonNode rec = data(request(HttpMethod.GET, "/api/ai/dispatch/recommend?siteId=" + siteId, null, t1.adminToken), 200);
        assertEquals(0, rec.path("chargePlan").size(), "无峰谷价差不应给出充放电计划");
        assertEquals(0, rec.path("dischargePlan").size());
        assertEquals(0.0, rec.path("expectedArbitrage").asDouble(), 0.001);
    }

    @Test
    void forecastEndpointsEnforceDataSiteAndRoleBoundaries() {
        Tenant t2 = newTenant(1);
        Long foreignSite = t2.sites.get(0);
        data(request(HttpMethod.GET, "/api/ai/load-forecast?siteId=" + foreignSite, null, t1.adminToken), 403);
        data(request(HttpMethod.GET, "/api/ai/dispatch/recommend?siteId=" + foreignSite, null, t1.adminToken), 403);

        data(request(HttpMethod.GET, "/api/ai/load-forecast?siteId=" + siteId, null, t1.adminToken), 422);

        JsonNode insight = data(request(HttpMethod.POST, "/api/ai/insight?siteId=" + siteId, null, t1.adminToken), 200);
        assertFalse(insight.path("enabled").asBoolean(), "未配置 base-url：不调用模型，仍返回事实表");
        assertTrue(insight.path("facts").has("dispatchRecommendTomorrow"));
        assertTrue(insight.path("facts").path("loadForecastTomorrow").has("unavailable"), "无负荷数据如实标注不可用");
    }

    private void touPeriods(Long scheme, String valley, String flat, String peak) {
        jdbcTemplate.update("INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                        + "(?, 'valley', '00:00', '04:00', ?), (?, 'flat', '04:00', '10:00', ?), "
                        + "(?, 'peak', '10:00', '14:00', ?), (?, 'flat', '14:00', '00:00', ?)",
                scheme, new java.math.BigDecimal(valley), scheme, new java.math.BigDecimal(flat),
                scheme, new java.math.BigDecimal(peak), scheme, new java.math.BigDecimal(flat));
    }

    private void seedLoad(int kw) {
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
        for (int back = 1; back <= 3; back++) {
            LocalDate day = LocalDate.now().minusDays(back);
            jdbcTemplate.update("INSERT INTO device_telemetry (time, device_sn, metric, value) "
                            + "SELECT g, ?, 'activePower', ? FROM generate_series(CAST(? AS timestamp), CAST(? AS timestamp), interval '30 minutes') g",
                    sn, new java.math.BigDecimal(kw), day.atStartOfDay(), day.atTime(23, 30));
        }
    }

    private List<Integer> hours(JsonNode plan) {
        List<Integer> out = new ArrayList<>();
        for (JsonNode p : plan) out.add(p.path("hour").asInt());
        return out;
    }

    private List<String> statuses() {
        return jdbcTemplate.queryForList("SELECT status FROM dispatch_strategy WHERE site_id = ? ORDER BY version_no",
                String.class, siteId);
    }

    private Map<String, Object> dispatchBody(Long device, String mode) {
        return Map.of("deviceId", device, "mode", mode);
    }

    private Tenant newTenant(int siteCount) {
        Tenant t = new Tenant();
        t.suffix = UUID.randomUUID().toString();
        t.tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, "IT-AI-" + t.suffix);
        for (int i = 0; i < siteCount; i++) {
            t.sites.add(jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                    Long.class, t.tenantId, "IT-AI-" + i + "-" + t.suffix));
        }
        t.roleId = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin',?,'TENANT') RETURNING id",
                Long.class, t.tenantId, "IT-AI-" + t.suffix);
        for (String module : List.of("asset", "storage", "energy", "dashboard")) {
            jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,?,?,1)",
                    t.tenantId, module, module);
        }
        tenants.add(t);
        Long adminId = createUser(t, "admin-");
        jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", adminId, t.roleId);
        for (Long s : t.sites) jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", adminId, s);
        t.adminToken = login("admin-" + t.suffix);
        return t;
    }

    private Long createUser(Tenant t, String prefix) {
        Long id = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (?,?,?,true) RETURNING id",
                Long.class, t.tenantId, prefix + t.suffix, new BCryptPasswordEncoder().encode(PASS));
        t.users.add(id);
        return id;
    }

    private Long createDevice(Tenant t, Long site, String serial) {
        t.serials.add(serial);
        Long productId = jdbcTemplate.queryForObject("SELECT id FROM product_template WHERE category = 'meter' AND deleted = 0 ORDER BY id LIMIT 1", Long.class);
        JsonNode device = data(request(HttpMethod.POST, "/api/devices", Map.of("siteId", site, "productId", productId,
                "sn", serial, "name", serial, "protocol", "mqtt"), t.adminToken), 200);
        return device.path("id").asLong();
    }

    private String login(String username) {
        return data(request(HttpMethod.POST, "/api/auth/login", Map.of("username", username, "password", PASS), null), 200)
                .path("token").asText();
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, Object body, String credential) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (credential != null) headers.setBearerAuth(credential);
        return restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode data(ResponseEntity<JsonNode> response, int expectedStatus) {
        assertEquals(expectedStatus, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        assertEquals(expectedStatus == 200 ? 0 : expectedStatus, response.getBody().path("code").asInt());
        return response.getBody().path("data");
    }
}
