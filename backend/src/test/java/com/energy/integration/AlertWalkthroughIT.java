package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.alert.engine.AlertTimeoutRecoveryJob;
import com.energy.common.context.TenantContext;
import com.energy.device.service.TelemetryBuffer;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 6 站走查：遥测帧 → 告警评估链（阈值 / 去重 / 静默 / 恢复 / 超时恢复）的端到端验证。
 * 规则、确认、静默走真实 HTTP；遥测经真实上报接口入缓冲，显式 flush 触发评估。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false", "energy.redis-state-ttl-seconds=60",
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AlertWalkthroughIT extends AbstractIT {

    @Autowired private TelemetryBuffer buffer;
    @Autowired private StringRedisTemplate redis;
    @Autowired private AlertTimeoutRecoveryJob timeoutJob;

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
    private Long siteId, deviceId;
    private String sn, deviceKey, metric;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        t1 = newTenant(2);
        siteId = t1.sites.get(0);
        sn = "IT-ALERT-" + t1.suffix;
        deviceId = createDevice(t1, siteId, sn);
        JsonNode issued = data(request(HttpMethod.POST, "/api/device-auth/devices/" + deviceId + "/keys", null, t1.adminToken), 200);
        deviceKey = issued.path("key").asText();
        assertFalse(deviceKey.isBlank());
        metric = "wk_" + t1.suffix.substring(0, 8);
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        try {
            buffer.flush();
            for (Tenant t : tenants) {
                for (Long userId : t.users) StpUtil.logout(userId);
                List<Long> ruleIds = jdbcTemplate.queryForList("SELECT id FROM alert_rule WHERE tenant_id = ?", Long.class, t.tenantId);
                for (Long ruleId : ruleIds) redis.delete("alert:silence:" + ruleId);
                jdbcTemplate.update("DELETE FROM alert_record WHERE tenant_id = ?", t.tenantId);
                jdbcTemplate.update("DELETE FROM alert_rule WHERE tenant_id = ?", t.tenantId);
                for (String serial : t.serials) {
                    jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", serial);
                    redis.delete("device:state:" + serial);
                    jdbcTemplate.update("DELETE FROM device_api_key WHERE device_id IN (SELECT id FROM device_instance WHERE sn = ?)", serial);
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
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void firesDedupsAcksAndRecoversOnNormalValue() {
        Long ruleId = createRule(t1.adminToken, siteId, deviceId, "gt", "80", "温度 {value} 超过 {threshold}");

        report(sn, "90");
        buffer.flush();
        assertEquals(1L, recordCount(null));
        jdbcTemplate.query("SELECT * FROM alert_record WHERE tenant_id = ? AND metric = ?", rs -> {
            assertEquals("active", rs.getString("status"));
            assertEquals("urgent", rs.getString("level"));
            assertEquals(ruleId.longValue(), rs.getLong("rule_id"));
            assertEquals(deviceId.longValue(), rs.getLong("device_id"));
            assertEquals(siteId.longValue(), rs.getLong("site_id"));
            assertTrue(rs.getString("message").contains("温度 90 超过 80"), rs.getString("message"));
        }, t1.tenantId, metric);

        report(sn, "95");
        buffer.flush();
        assertEquals(1L, recordCount(null), "同规则同设备已有 active 告警，不应再新增");

        Long recordId = jdbcTemplate.queryForObject("SELECT id FROM alert_record WHERE tenant_id = ? AND metric = ?", Long.class, t1.tenantId, metric);
        assertEquals("ack", data(request(HttpMethod.POST, "/api/alert/records/" + recordId + "/ack", null, t1.adminToken), 200).path("status").asText());
        data(request(HttpMethod.POST, "/api/alert/records/" + recordId + "/ack", null, t1.adminToken), 409);

        report(sn, "96");
        buffer.flush();
        assertEquals(1L, recordCount(null), "已确认(ack)仍属未恢复，继续参与去重");

        report(sn, "50");
        buffer.flush();
        assertEquals(1L, recordCount("recovered"), "值回落自动恢复");
        assertNotNull(jdbcTemplate.queryForObject("SELECT recover_time FROM alert_record WHERE id = ?", Object.class, recordId));
        assertNotNull(jdbcTemplate.queryForObject("SELECT ack_time FROM alert_record WHERE id = ?", Object.class, recordId),
                "恢复不应抹掉确认时间");

        report(sn, "91");
        buffer.flush();
        assertEquals(2L, recordCount(null), "恢复后再次越限应新建告警");
        assertEquals(1L, recordCount("active"));
    }

    @Test
    void silencedRuleProducesNoAlertUntilCleared() {
        Long ruleId = createRule(t1.adminToken, siteId, deviceId, "gt", "80", null);
        data(request(HttpMethod.POST, "/api/alert/silence", Map.of("ruleId", ruleId, "minutes", 5), t1.adminToken), 200);
        JsonNode active = data(request(HttpMethod.GET, "/api/alert/silence/active", null, t1.adminToken), 200);
        boolean listed = false;
        for (JsonNode id : active) listed |= id.asLong() == ruleId;
        assertTrue(listed, "静默列表应含该规则");

        report(sn, "90");
        buffer.flush();
        assertEquals(0L, recordCount(null), "静默期内不产生告警");

        data(request(HttpMethod.POST, "/api/alert/silence/" + ruleId + "/clear", null, t1.adminToken), 200);
        report(sn, "91");
        buffer.flush();
        assertEquals(1L, recordCount("active"), "解除静默后越限帧恢复触发");
    }

    @Test
    void timeoutJobRecoversOnlyWhenDeviceStoppedReporting() {
        createRule(t1.adminToken, siteId, deviceId, "gt", "80", null);
        report(sn, "90");
        buffer.flush();
        assertEquals(1L, recordCount("active"));

        // 全量套件共享 DB15：本类 5min 周期任务的租约可能被同上下文上一次后台触发持有（TTL 4min），
        // 手动直调会被租约挡下静默跳过。测试语义是验证恢复 SQL 本身，删除租约键保证直调必然执行。
        redis.delete("energy:lease:alert-timeout-recovery");
        timeoutJob.recoverTimeoutAlerts();
        assertEquals(1L, recordCount("active"), "设备仍在上报，不应被超时恢复");

        jdbcTemplate.update("UPDATE device_telemetry SET time = now() - interval '2 hours' WHERE device_sn = ?", sn);
        redis.delete("energy:lease:alert-timeout-recovery");
        timeoutJob.recoverTimeoutAlerts();
        assertEquals(1L, recordCount("recovered"), "停报超过 30 分钟应自动恢复");
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT recover_time FROM alert_record WHERE tenant_id = ? AND metric = ?", Object.class, t1.tenantId, metric));
    }

    @Test
    void nonAdminCanReadButNotManageRulesOrAcknowledge() {
        createRule(t1.adminToken, siteId, deviceId, "gt", "80", null);
        report(sn, "90");
        buffer.flush();
        Long recordId = jdbcTemplate.queryForObject("SELECT id FROM alert_record WHERE tenant_id = ? AND metric = ?", Long.class, t1.tenantId, metric);

        Long opsId = createUser(t1, "ops-");
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", opsId, siteId);
        String ops = login("ops-" + t1.suffix);

        data(request(HttpMethod.POST, "/api/alert/rules", ruleBody(siteId, deviceId, "gt", "70", null), ops), 403);
        data(request(HttpMethod.POST, "/api/alert/records/" + recordId + "/ack", null, ops), 403);
        assertEquals("active", jdbcTemplate.queryForObject("SELECT status FROM alert_record WHERE id = ?", String.class, recordId));

        JsonNode page = data(request(HttpMethod.GET, "/api/alert/records?siteId=" + siteId, null, ops), 200);
        assertEquals(1, page.path("records").size(), "普通用户可读到所绑站点的告警");
    }

    @Test
    void ruleCannotBindDeviceOutsideTenantOrSite() {
        Tenant t2 = newTenant(1);
        Long foreignDevice = createDevice(t2, t2.sites.get(0), "IT-ALERT-OTHER-" + t2.suffix);
        Long otherSiteDevice = createDevice(t1, t1.sites.get(1), "IT-ALERT-SITEB-" + t1.suffix);

        data(request(HttpMethod.POST, "/api/alert/rules", ruleBody(null, foreignDevice, "gt", "80", null), t1.adminToken), 404);
        data(request(HttpMethod.POST, "/api/alert/rules", ruleBody(null, 999_999_999L, "gt", "80", null), t1.adminToken), 404);
        data(request(HttpMethod.POST, "/api/alert/rules", ruleBody(siteId, otherSiteDevice, "gt", "80", null), t1.adminToken), 400);
        assertEquals(0L, jdbcTemplate.queryForObject("SELECT count(*) FROM alert_rule WHERE tenant_id = ?", Long.class, t1.tenantId));

        Long ruleId = createRule(t1.adminToken, siteId, deviceId, "gt", "80", null);
        data(request(HttpMethod.PUT, "/api/alert/rules/" + ruleId, ruleBody(siteId, foreignDevice, "gt", "80", null), t1.adminToken), 404);
        assertEquals(deviceId, jdbcTemplate.queryForObject("SELECT device_id FROM alert_rule WHERE id = ?", Long.class, ruleId));
    }

    @Test
    void disablingRuleRecoversItsActiveAlerts() {
        Long ruleId = createRule(t1.adminToken, siteId, deviceId, "gt", "80", null);
        report(sn, "90");
        buffer.flush();
        assertEquals(1L, recordCount("active"));

        Map<String, Object> body = new java.util.HashMap<>(ruleBody(siteId, deviceId, "gt", "80", null));
        body.put("enabled", 0);
        data(request(HttpMethod.PUT, "/api/alert/rules/" + ruleId, body, t1.adminToken), 200);
        assertEquals(1L, recordCount("recovered"), "停用规则级联恢复其 active 告警");
    }

    private Tenant newTenant(int siteCount) {
        Tenant t = new Tenant();
        t.suffix = UUID.randomUUID().toString();
        t.tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, "IT-ALERT-" + t.suffix);
        for (int i = 0; i < siteCount; i++) {
            t.sites.add(jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                    Long.class, t.tenantId, "IT-ALERT-" + i + "-" + t.suffix));
        }
        t.roleId = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin',?,'TENANT') RETURNING id",
                Long.class, t.tenantId, "IT-ALERT-" + t.suffix);
        for (String module : List.of("asset", "dashboard", "alert")) {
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

    private Map<String, Object> ruleBody(Long site, Long device, String op, String threshold, String tpl) {
        Map<String, Object> body = new java.util.HashMap<>();
        if (site != null) body.put("siteId", site);
        if (device != null) body.put("deviceId", device);
        body.put("metric", metric);
        body.put("op", op);
        body.put("threshold", new BigDecimal(threshold));
        body.put("level", "urgent");
        if (tpl != null) body.put("messageTpl", tpl);
        return body;
    }

    /**
     * 复审 SEC-03：批量恢复一次最多 1000 条——超限 400 且不落任何恢复。
     */
    @Test
    void batchRecoverRejectsOverSizedIdList() {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            ids.add(900000L + i);
        }
        // 复审 SEC-03：批量恢复一次最多 1000 条——超限 400（拦截器统一信封），不落任何恢复
        ResponseEntity<JsonNode> resp = request(HttpMethod.POST, "/api/alert/records/batch-recover",
                java.util.Map.of("ids", ids), t1.adminToken);
        assertEquals(400, resp.getBody().path("code").asInt(), "超限批量应 400");
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_record WHERE tenant_id = ? AND status = 'recovered' AND metric LIKE 'wk_%'",
                Integer.class, t1.tenantId), "超限批量不应产生任何恢复");
    }

    private Long createRule(String token, Long site, Long device, String op, String threshold, String tpl) {
        return data(request(HttpMethod.POST, "/api/alert/rules", ruleBody(site, device, op, threshold, tpl), token), 200).path("id").asLong();
    }

    private String login(String username) {
        JsonNode loggedIn = data(request(HttpMethod.POST, "/api/auth/login", Map.of("username", username, "password", PASS), null), 200);
        return loggedIn.path("token").asText();
    }

    private void report(String serial, String value) {
        data(request(HttpMethod.POST, "/api/devices/telemetry", Map.of("sn", serial, "metric", metric,
                "value", new BigDecimal(value), "ts", LocalDateTime.now().minusMinutes(1).withNano(0).toString()), deviceKey), 200);
    }

    private long recordCount(String status) {
        return status == null
                ? jdbcTemplate.queryForObject("SELECT count(*) FROM alert_record WHERE tenant_id = ? AND metric = ?", Long.class, t1.tenantId, metric)
                : jdbcTemplate.queryForObject("SELECT count(*) FROM alert_record WHERE tenant_id = ? AND metric = ? AND status = ?",
                        Long.class, t1.tenantId, metric, status);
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
