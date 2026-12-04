package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.config.TenantRowFilterInterceptor;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.lifecycle.DeviceLifecycleService;
import com.energy.evcs.service.ChargeSessionService;
import com.energy.iot.auth.DeviceApiKeyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 真实 HTTP + PG：会话、软删设备历史、设备凭据元数据的站点读边界。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteReadAuthorizationIT extends AbstractIT {
    @DynamicPropertySource
    static void isolatedProps(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.database", () -> "15");
        registry.add("energy.simulator.enabled", () -> "false");
        registry.add("energy.bus.enabled", () -> "false");
        registry.add("mqtt.enabled", () -> "false");
        registry.add("energy.billing.schedule-enabled", () -> "false");
    }

    private static final String PASSWORD = "IT-site-read-pass";
    private static final String[] HISTORY = {"asset-records", "lifecycle-events", "lifecycle-summary"};
    @Autowired private ChargeSessionService sessions;
    @Autowired private DeviceLifecycleService lifecycle;
    @Autowired private DeviceApiKeyService keys;

    private long tenant;
    private long foreignTenant;
    private long siteA;
    private long siteB;
    private long siteC;
    private long deviceA;
    private long deviceB;
    private long deviceC;
    private long retiredA;
    private long retiredB;
    private long retiredC;
    private long sessionA;
    private long sessionB;
    private String token;
    private String emptyToken;
    private String foreignToken;
    private final List<Long> fixtureUsers = new ArrayList<>();

    @BeforeEach
    void fixtures() {
        tenant = insert("INSERT INTO sys_tenant(name) VALUES ('IT-site-read') RETURNING id");
        foreignTenant = insert("INSERT INTO sys_tenant(name) VALUES ('IT-site-read-other') RETURNING id");
        for (long t : new long[]{tenant, foreignTenant}) {
            jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) "
                    + "VALUES (?,'evcs','IT充电',1),(?,'asset','IT设备',1)", t, t);
        }
        siteA = site(tenant);
        siteB = site(tenant);
        siteC = site(foreignTenant);
        deviceA = device(tenant, siteA, false);
        deviceB = device(tenant, siteB, false);
        deviceC = device(foreignTenant, siteC, false);
        retiredA = device(tenant, siteA, true);
        retiredB = device(tenant, siteB, true);
        retiredC = device(foreignTenant, siteC, true);
        sessionA = session(tenant, siteA, deviceA);
        sessionB = session(tenant, siteB, deviceB);
        session(foreignTenant, siteC, deviceC);
        token = user(tenant, siteA);
        emptyToken = user(tenant, null);
        foreignToken = user(foreignTenant, siteC);
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        for (Long userId : fixtureUsers) StpUtil.logout(userId);
        fixtureUsers.clear();
        for (String table : List.of("charge_session", "device_api_key", "device_asset_record",
                "device_lifecycle_event", "device_instance")) {
            jdbcTemplate.update("DELETE FROM " + table + " WHERE tenant_id IN (?,?)", tenant, foreignTenant);
        }
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id IN "
                + "(SELECT id FROM sys_user WHERE tenant_id IN (?,?))", tenant, foreignTenant);
        jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id IN (?,?)", tenant, foreignTenant);
        jdbcTemplate.update("DELETE FROM site WHERE tenant_id IN (?,?)", tenant, foreignTenant);
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id IN (?,?)", tenant, foreignTenant);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id IN (?,?)", tenant, foreignTenant);
    }

    @Test
    void explicitChargeSiteRequiresVisibility() {
        assertStatus(200, get("/api/evcs/sessions?siteId=" + siteA, token));
        assertStatus(403, get("/api/evcs/sessions?siteId=" + siteB, token));
        assertStatus(403, get("/api/evcs/sessions?siteId=" + siteC, token));
    }

    @Test
    void defaultAndZeroChargeListsContainOnlyVisibleSessions() {
        for (String query : List.of("", "?siteId=0", "?status=finished&page=1&size=1")) {
            Map<String, Object> page = data(get("/api/evcs/sessions" + query, token));
            assertEquals(1, ((Number) page.get("total")).intValue());
            assertEquals(List.of(sessionA), records(page).stream().map(r -> ((Number) r.get("id")).longValue()).toList());
        }
    }

    @Test
    void chargePageHandlesBoundsAndKeepsVisibleTotal() {
        String path = "/api/evcs/sessions?";
        jdbcTemplate.update("""
                INSERT INTO charge_session(tenant_id, site_id, device_id, device_sn, status, start_time)
                SELECT ?, ?, ?, sn, 'finished', '2026-08-04 10:00:00'
                FROM device_instance CROSS JOIN generate_series(1, 500) WHERE id = ?
                """, tenant, siteA, deviceA, deviceA);
        Map<String, Object> first = data(get(path + "page=0&size=9223372036854775807", token));
        Map<String, Object> last = data(get(path + "page=2&size=500", token));
        assertEquals(501, ((Number) first.get("total")).intValue());
        assertEquals(500, records(first).size());
        assertEquals(1, records(last).size());
        assertFalse(records(first).contains(records(last).getFirst()));
        for (String query : List.of("page=9223372036854775807&size=500", "page=1&size=-1", "page=1&size=0")) {
            Map<String, Object> empty = data(get(path + query, token));
            assertEquals(501, ((Number) empty.get("total")).intValue());
            assertTrue(records(empty).isEmpty());
        }
    }

    @Test
    void emptyChargeScopeReturnsEmptyPageForDefaultAndZero() {
        for (String query : List.of("", "?siteId=0")) {
            Map<String, Object> page = data(get("/api/evcs/sessions" + query, emptyToken));
            assertEquals(0, ((Number) page.get("total")).intValue());
            assertTrue(records(page).isEmpty());
        }
    }

    @Test
    void nullVisibleScopeStillPreservesChargeTenantRestriction() {
        TenantContext.setTenantId(tenant);
        TenantContext.setVisibleSiteIds(null);
        TenantContext.setCrossTenant(true);
        for (Long site : new Long[]{null, 0L}) {
            Map<String, Object> page = sessions.page(site, null, 1, 20);
            List<com.energy.evcs.entity.ChargeSession> rows =
                    (List<com.energy.evcs.entity.ChargeSession>) page.get("records");
            assertEquals(Set.of(sessionA, sessionB), Set.copyOf(rows.stream()
                    .map(com.energy.evcs.entity.ChargeSession::getId).toList()));
        }
    }

    @Test
    void chargeDefaultListCannotReadForeignTenant() {
        Map<String, Object> page = data(get("/api/evcs/sessions", foreignToken));
        assertEquals(1, ((Number) page.get("total")).intValue());
        assertEquals(siteC, ((Number) records(page).getFirst().get("siteId")).longValue());
    }

    @Test
    void retiredHistoryRemainsReadableAtBoundSite() {
        for (String route : HISTORY) {
            ResponseEntity<Map> response = get(history(retiredA, route), token);
            assertStatus(200, response);
            if (route.equals("lifecycle-summary")) {
                assertEquals(Map.of("assetRecords", 1, "events", 1), response.getBody().get("data"));
            } else {
                List<Map<String, Object>> rows = (List<Map<String, Object>>) response.getBody().get("data");
                assertEquals(1, rows.size());
                assertEquals(retiredA, ((Number) rows.getFirst().get("deviceId")).longValue());
            }
        }
    }

    @Test
    void retiredHistoryRequiresSiteBinding() {
        for (String route : HISTORY) {
            assertStatus(403, get(history(retiredB, route), token));
            assertStatus(403, get(history(retiredA, route), emptyToken));
        }
    }

    @Test
    void retiredHistoryLookupIsTenantScoped() {
        assertTrue(TenantRowFilterInterceptor.isTenantTable("device_instance"));
        for (String route : HISTORY) {
            assertStatus(404, get(history(retiredC, route), token));
            assertStatus(404, get(history(retiredA, route), foreignToken));
        }
    }

    @Test
    void missingHistoryDeviceReturns404() {
        for (String route : HISTORY) {
            assertStatus(404, get(history(Long.MAX_VALUE, route), token));
        }
    }

    @Test
    void activeHistoryKeepsExistingSiteBoundary() {
        for (String route : HISTORY) {
            assertStatus(200, get(history(deviceA, route), token));
            assertStatus(403, get(history(deviceB, route), token));
        }
    }

    @Test
    void keyMetadataRequiresSiteBindingAndOmitsSecrets() {
        ResponseEntity<Map> response = get(keyPath(deviceA), token);
        assertStatus(200, response);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) response.getBody().get("data");
        assertEquals(1, rows.size());
        assertEquals("TEST", rows.getFirst().get("keySuffix"));
        assertEquals(deviceA, ((Number) rows.getFirst().get("deviceId")).longValue());
        assertTrue(rows.getFirst().keySet().stream().noneMatch(k -> k.toLowerCase().contains("hash")
                || k.toLowerCase().contains("secret") || k.equals("key") || k.toLowerCase().contains("plain")));
        assertFalse(response.getBody().toString().contains("IT-noncredential-"));
        assertStatus(403, get(keyPath(deviceB), token));
        assertStatus(403, get(keyPath(deviceA), emptyToken));
        assertStatus(404, get(keyPath(deviceC), token));
        assertStatus(404, get(keyPath(Long.MAX_VALUE), token));
    }

    @Test
    void directKeyServiceCannotBypassTenantOrSiteGuards() {
        TenantContext.setTenantId(tenant);
        TenantContext.setVisibleSiteIds(Set.of(siteA));
        assertEquals(deviceA, keys.listByDevice(deviceA).getFirst().getDeviceId());
        assertThrows(SecurityException.class, () -> keys.listByDevice(deviceB));
        assertBusiness404(() -> keys.listByDevice(deviceC));
        assertBusiness404(() -> keys.listByDevice(Long.MAX_VALUE));
        TenantContext.clear();
        BusinessException denied = assertThrows(BusinessException.class, () -> keys.listByDevice(deviceA));
        assertEquals(403, denied.getCode());
    }

    @Test
    void retiredHistoryDoesNotEnableWrites() {
        TenantContext.setTenantId(tenant);
        TenantContext.setVisibleSiteIds(Set.of(siteA));
        assertBusiness404(() -> lifecycle.addAssetRecord(retiredA, "maintain", "IT", "IT"));
        assertBusiness404(() -> lifecycle.addEvent(retiredA, "bind", "IT"));
    }

    private void assertBusiness404(org.junit.jupiter.api.function.Executable operation) {
        assertEquals(404, assertThrows(BusinessException.class, operation).getCode());
    }

    /** 复审 CC-01：V84 后同租户多站点夹具须唯一名（siteA/siteB 同名会撞部分唯一索引） */
    private long site(long t) {
        return insert("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id", t,
                "IT-site-read-" + SITE_SEQ.incrementAndGet());
    }

    private static final java.util.concurrent.atomic.AtomicInteger SITE_SEQ = new java.util.concurrent.atomic.AtomicInteger();

    private long device(long t, long site, boolean retired) {
        long product = jdbcTemplate.queryForObject("SELECT id FROM product_template ORDER BY id LIMIT 1", Long.class);
        long id = insert("INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,status,deleted) "
                        + "VALUES (?,?,?,?,'IT-site-read',?,?) RETURNING id", t, site, product,
                "IT-SITE-READ-" + UUID.randomUUID(), retired ? "scrapped" : "offline", retired ? 1 : 0);
        jdbcTemplate.update("INSERT INTO device_asset_record(tenant_id,device_id,record_type,content) VALUES (?,?,'maintain','IT-history')", t, id);
        jdbcTemplate.update("INSERT INTO device_lifecycle_event(tenant_id,device_id,event_type,detail) VALUES (?,?,'register','IT-history')", t, id);
        if (!retired) {
            jdbcTemplate.update("INSERT INTO device_api_key(tenant_id,device_id,key_hash,key_suffix,status) VALUES (?,?,?,'TEST','revoked')",
                    t, id, "IT-noncredential-" + UUID.randomUUID());
        }
        return id;
    }

    private long session(long t, long site, long device) {
        return insert("INSERT INTO charge_session(tenant_id,site_id,device_id,device_sn,status,start_time) "
                + "VALUES (?,?,?,'IT-site-read','finished',now()) RETURNING id", t, site, device);
    }

    private String user(long t, Long site) {
        String name = "IT-sr-" + UUID.randomUUID();
        long id = insert("INSERT INTO sys_user(tenant_id,username,password) VALUES (?,?,?) RETURNING id", t, name,
                new BCryptPasswordEncoder().encode(PASSWORD));
        fixtureUsers.add(id);
        if (site != null) jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", id, site);
        return login(name, PASSWORD);
    }

    private long insert(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Long.class, args);
    }

    private String history(long device, String route) { return "/api/devices/" + device + "/" + route; }
    private String keyPath(long device) { return "/api/device-auth/devices/" + device + "/keys"; }

    private String login(String username, String password) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> response = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), headers), Map.class);
        return String.valueOf(data(response).get("token"));
    }

    private ResponseEntity<Map> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer " + token);
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<Void>(headers), Map.class);
    }

    private int code(ResponseEntity<Map> response) {
        return ((Number) response.getBody().get("code")).intValue();
    }

    private void assertStatus(int expected, ResponseEntity<Map> response) {
        assertEquals(expected, response.getStatusCode().value(), () -> String.valueOf(response.getBody()));
        assertEquals(expected == 200 ? 0 : expected, code(response), () -> String.valueOf(response.getBody()));
    }

    private Map<String, Object> data(ResponseEntity<Map> response) {
        assertStatus(200, response);
        return (Map<String, Object>) response.getBody().get("data");
    }

    private List<Map<String, Object>> records(Map<String, Object> page) {
        return (List<Map<String, Object>>) page.get("records");
    }
}
