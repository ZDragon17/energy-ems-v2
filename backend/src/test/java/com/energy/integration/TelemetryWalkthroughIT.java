package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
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
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false", "energy.redis-state-ttl-seconds=60",
        // The scheduler's initial delay also uses this interval; only explicit flushes may persist frames.
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TelemetryWalkthroughIT extends AbstractIT {
    @Autowired private TelemetryBuffer buffer;
    @Autowired private StringRedisTemplate redis;
    private Long tenantId, siteId, roleId, deviceId;
    private final List<Long> users = new ArrayList<>();
    private final List<String> serials = new ArrayList<>();
    private String adminToken, deviceKey, sn, suffix;
    private final LocalDateTime frameTime = LocalDateTime.now().minusHours(1).withNano(0);

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString();
        sn = "IT-WALK-" + suffix;
        tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, sn);
        siteId = jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                Long.class, tenantId, sn);
        roleId = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin',?,'TENANT') RETURNING id",
                Long.class, tenantId, sn);
        for (String module : List.of("asset", "dashboard")) {
            jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,?,?,1)",
                    tenantId, module, module);
        }
        Long adminId = createUser("admin-");
        jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", adminId, roleId);
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", adminId, siteId);
        adminToken = login("admin-" + suffix);
        deviceId = createDevice(sn);
        JsonNode issued = data(request(HttpMethod.POST, "/api/device-auth/devices/" + deviceId + "/keys", null, adminToken), 200);
        assertTrue(issued.path("key").isTextual(), "Key issuance must return a device credential");
        deviceKey = issued.path("key").asText();
        assertFalse(deviceKey.isBlank(), "Issued device credential must not be blank");
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        try {
            for (Long userId : users) StpUtil.logout(userId);
            buffer.flush();
            for (String serial : serials) {
                jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", serial);
                redis.delete("device:state:" + serial);
                jdbcTemplate.update("DELETE FROM device_api_key WHERE device_id IN (SELECT id FROM device_instance WHERE sn = ?)", serial);
                jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id IN (SELECT id FROM device_instance WHERE sn = ?)", serial);
                jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", serial);
            }
            for (Long userId : users) {
                jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
                jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
            }
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
            jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void acceptsBeforePersistenceThenExposesStateAndDashboardCurve() {
        assertEquals(tenantId, jdbcTemplate.queryForObject("SELECT tenant_id FROM device_instance WHERE id = ?", Long.class, deviceId));
        assertEquals(siteId, jdbcTemplate.queryForObject("SELECT site_id FROM device_instance WHERE id = ?", Long.class, deviceId));
        assertEquals("offline", jdbcTemplate.queryForObject("SELECT status FROM device_instance WHERE id = ?", String.class, deviceId));
        data(report(sn, "soc", "42.5", deviceKey), 200);
        assertEquals(0L, telemetryCount());
        long beforeFlush = System.currentTimeMillis() - 1000;
        buffer.flush();
        assertEquals(1L, telemetryCount());
        jdbcTemplate.query("SELECT value,time,site_id FROM device_telemetry WHERE device_sn = ? AND metric = 'soc'", rs -> {
            assertEquals(0, new BigDecimal("42.5").compareTo(rs.getBigDecimal("value")));
            assertEquals(frameTime, rs.getTimestamp("time").toLocalDateTime());
            assertEquals(siteId.longValue(), rs.getLong("site_id"));
        }, sn);
        assertEquals("online", jdbcTemplate.queryForObject("SELECT status FROM device_instance WHERE id = ?", String.class, deviceId));
        Timestamp heartbeat = jdbcTemplate.queryForObject("SELECT last_heartbeat FROM device_instance WHERE id = ?", Timestamp.class, deviceId);
        assertNotNull(heartbeat);
        assertTrue(heartbeat.getTime() >= beforeFlush && heartbeat.getTime() <= System.currentTimeMillis());
        JsonNode state = data(request(HttpMethod.GET, "/api/devices/" + deviceId + "/state", null, adminToken), 200);
        assertEquals(42.5, state.path("soc").asDouble());
        data(report(sn, "activePower", "123.75", deviceKey), 200);
        assertEquals(1L, telemetryCount());
        buffer.flush();
        assertEquals(2L, telemetryCount());
        JsonNode curve = data(request(HttpMethod.GET, "/api/revenue/power-curve", null, adminToken), 200);
        boolean found = false;
        for (JsonNode value : curve.path("load")) found |= value.asDouble() == 123.75;
        assertTrue(found, "Visible meter activePower must reach the real dashboard curve");
    }

    @Test
    void rejectsMissingUserAndWrongDeviceCredentialsWithoutWriting() {
        String otherSn = "IT-OTHER-" + suffix;
        createDevice(otherSn);
        data(report(sn, "soc", "42.5", null), 401);
        data(report(sn, "soc", "42.5", adminToken), 401);
        data(report(otherSn, "soc", "42.5", deviceKey), 401);
        assertEquals(0L, telemetryCount());
        buffer.flush();
        assertEquals(0L, telemetryCount());
        for (String serial : serials) assertFalse(Boolean.TRUE.equals(redis.hasKey("device:state:" + serial)));
    }

    @Test
    void deniesSameTenantUserWithoutSiteBinding() {
        data(report(sn, "soc", "42.5", deviceKey), 200);
        buffer.flush();
        createUser("unbound-");
        String token = login("unbound-" + suffix);
        data(request(HttpMethod.GET, "/api/devices/" + deviceId + "/state", null, token), 403);
    }

    private Long createUser(String prefix) {
        Long id = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (?,?,?,true) RETURNING id",
                Long.class, tenantId, prefix + suffix, new BCryptPasswordEncoder().encode("walkthrough-pass"));
        users.add(id);
        return id;
    }

    private Long createDevice(String serial) {
        serials.add(serial);
        Long productId = jdbcTemplate.queryForObject("SELECT id FROM product_template WHERE category = 'meter' AND deleted = 0 ORDER BY id LIMIT 1", Long.class);
        JsonNode device = data(request(HttpMethod.POST, "/api/devices", Map.of("siteId", siteId, "productId", productId,
                "sn", serial, "name", serial, "protocol", "mqtt"), adminToken), 200);
        assertTrue(device.path("id").canConvertToLong());
        return device.path("id").asLong();
    }

    private String login(String username) {
        JsonNode loggedIn = data(request(HttpMethod.POST, "/api/auth/login",
                Map.of("username", username, "password", "walkthrough-pass"), null), 200);
        assertTrue(loggedIn.path("token").isTextual(), "Login must return a user credential");
        return loggedIn.path("token").asText();
    }

    private ResponseEntity<JsonNode> report(String serial, String metric, String value, String credential) {
        return request(HttpMethod.POST, "/api/devices/telemetry",
                Map.of("sn", serial, "metric", metric, "value", new BigDecimal(value), "ts", frameTime.toString()), credential);
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, Object body, String credential) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (credential != null) headers.setBearerAuth(credential);
        return restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode data(ResponseEntity<JsonNode> response, int expectedStatus) {
        assertEquals(expectedStatus, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(expectedStatus == 200 ? 0 : expectedStatus, response.getBody().path("code").asInt());
        return response.getBody().path("data");
    }

    private long telemetryCount() {
        return serials.stream().mapToLong(serial -> jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_telemetry WHERE device_sn = ?", Long.class, serial)).sum();
    }
}
