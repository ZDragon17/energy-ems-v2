package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设备站点归属（真实 Spring/PG/HTTP）：
 * - 站点是设备租户事实源：超管为客户站点代建，设备租户=站点租户；
 * - 租户管理员不可在不可见/他租户站点创建设备；
 * - 跨租户迁站一律拒绝（含超管），已有历史遥测的同租户迁站 409；无历史同租户迁站允许；
 * - 设备租户与站点租户不一致的历史脏数据对非超管拒绝读取。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeviceTenantOwnershipIT extends AccessITBase {

    private static final long CUSTOMER_TENANT = 9631L;
    private static final long CUSTOMER_SITE = 9632L;
    private static final long OWN_SITE_A = 9633L;
    private static final long OWN_SITE_B = 9634L;
    private static final long OPS_ADMIN_ROLE = 9635L;

    private Long productId;
    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update("INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?,'设备租户测试',1,0)", CUSTOMER_TENANT);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,?,'客户站点','factory',1,0)", CUSTOMER_SITE, CUSTOMER_TENANT);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,1,'自有站A','factory',1,0)", OWN_SITE_A);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,1,'自有站B','factory',1,0)", OWN_SITE_B);
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                + "VALUES (?,1,'admin','IT-租户管理员','TENANT',0)", OPS_ADMIN_ROLE);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (201, ?)", OPS_ADMIN_ROLE);
        productId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_template ORDER BY id LIMIT 1", Long.class);
        adminToken = login("admin", "admin123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn LIKE 'IT-OWN-%'");
        jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id IN "
                + "(SELECT id FROM device_instance WHERE sn LIKE 'IT-OWN-%')");
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn LIKE 'IT-OWN-%'");
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id = ?", OPS_ADMIN_ROLE);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", OPS_ADMIN_ROLE);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?,?,?)", CUSTOMER_SITE, OWN_SITE_A, OWN_SITE_B);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", CUSTOMER_TENANT);
    }

    @Test
    @DisplayName("超管为客户站点代建：设备租户=站点租户；租户管理员不可建到他租户站点")
    void createUsesTargetSiteTenant() {
        String sn = "IT-OWN-CREATE-" + System.nanoTime();
        ResponseEntity<Map> created = post("/api/devices", Map.of(
                "siteId", CUSTOMER_SITE, "productId", productId, "sn", sn, "name", "代建设备"), adminToken);
        assertEquals(0, code(created), "超管代建应成功: " + created.getBody());
        Map<String, Object> device = (Map<String, Object>) created.getBody().get("data");
        assertNotNull(device);
        assertEquals(CUSTOMER_TENANT, ((Number) device.get("tenantId")).longValue(),
                "设备租户必须取目标站点租户，而非操作者租户");
        assertEquals(CUSTOMER_TENANT, jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM device_instance WHERE id = ?", Long.class,
                ((Number) device.get("id")).longValue()));

        // 租户管理员（demo_ops + admin 角色）不可在他租户站点创建设备（站点不可见 → 403）
        String opsToken = login("demo_ops", "admin123");
        ResponseEntity<Map> denied = post("/api/devices", Map.of(
                "siteId", CUSTOMER_SITE, "productId", productId,
                "sn", "IT-OWN-DENIED-" + System.nanoTime(), "name", "越权设备"), opsToken);
        assertEquals(403, code(denied), "他租户站点应拒绝: " + denied.getBody());
    }

    @Test
    @DisplayName("跨租户迁站一律拒绝（含超管）；同租户有历史遥测 409；无历史允许")
    void siteMoveRules() {
        String sn = "IT-OWN-MOVE-" + System.nanoTime();
        Long deviceId = createDevice(sn, OWN_SITE_A, adminToken);

        // 跨租户：超管请求迁到他租户站点 → 409（普通编辑入口不做数据迁移）
        ResponseEntity<Map> cross = put("/api/devices/" + deviceId,
                Map.of("siteId", CUSTOMER_SITE, "productId", productId, "sn", sn, "name", "跨租户迁站"), adminToken);
        assertEquals(409, code(cross), "跨租户迁站应 409: " + cross.getBody());
        assertEquals(OWN_SITE_A, siteOf(deviceId), "拒绝后旧归属保持原样");

        // 同租户 + 已有历史遥测 → 409（避免历史账单归属漂移）
        jdbcTemplate.update("INSERT INTO device_telemetry(time, device_sn, metric, value) "
                + "VALUES (now(), ?, 'activePower', 1.0)", sn);
        ResponseEntity<Map> withHistory = put("/api/devices/" + deviceId,
                Map.of("siteId", OWN_SITE_B, "productId", productId, "sn", sn, "name", "有历史迁站"), adminToken);
        assertEquals(409, code(withHistory), "有历史遥测的迁站应 409: " + withHistory.getBody());
        assertEquals(OWN_SITE_A, siteOf(deviceId));

        // 同租户 + 无历史（另一台）→ 允许
        String cleanSn = "IT-OWN-CLEAN-" + System.nanoTime();
        Long cleanId = createDevice(cleanSn, OWN_SITE_A, adminToken);
        ResponseEntity<Map> moved = put("/api/devices/" + cleanId,
                Map.of("siteId", OWN_SITE_B, "productId", productId, "sn", cleanSn, "name", "无历史迁站"), adminToken);
        assertEquals(0, code(moved), "无历史同租户迁站应成功: " + moved.getBody());
        assertEquals(OWN_SITE_B, siteOf(cleanId));
        assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM device_instance WHERE id = ?", Long.class, cleanId), "迁站不改变租户");

        // 不存在站点 → 404
        ResponseEntity<Map> missing = put("/api/devices/" + cleanId,
                Map.of("siteId", 999_999L, "productId", productId, "sn", cleanSn, "name", "不存在站点"), adminToken);
        assertEquals(404, code(missing), "不存在站点应 404: " + missing.getBody());
        assertEquals(OWN_SITE_B, siteOf(cleanId));
    }

    @Test
    @DisplayName("租户管理员对他租户站点的迁站请求被拒；脏租户设备不可被非超管读取")
    void tenantScopedGuards() {
        String sn = "IT-OWN-SCOPED-" + System.nanoTime();
        Long deviceId = createDevice(sn, OWN_SITE_A, adminToken);

        String opsToken = login("demo_ops", "admin123");
        ResponseEntity<Map> foreign = put("/api/devices/" + deviceId,
                Map.of("siteId", CUSTOMER_SITE, "productId", productId, "sn", sn, "name", "租户越权"), opsToken);
        assertEquals(403, code(foreign), "他租户站点对租户管理员不可见应 403: " + foreign.getBody());
        assertEquals(OWN_SITE_A, siteOf(deviceId));

        // 历史脏数据：设备 tenant_id 与站点租户不一致 → 非超管读取拒绝（不在 GET 里修数据）
        String dirtySn = "IT-OWN-DIRTY-" + System.nanoTime();
        Long dirtyId = createDevice(dirtySn, OWN_SITE_A, adminToken);
        jdbcTemplate.update("UPDATE device_instance SET tenant_id = ? WHERE id = ?", CUSTOMER_TENANT, dirtyId);
        // 租户行级插件先把他租户行隐藏（404 按不存在处理），服务层 403 护栏是后一道；任一都算拒绝
        int dirtyCode = code(get("/api/devices/" + dirtyId, opsToken));
        assertTrue(dirtyCode == 403 || dirtyCode == 404, "租户不一致的设备应拒绝读取, 实际 code=" + dirtyCode);
        assertEquals(0, code(get("/api/devices/" + dirtyId, adminToken)), "超管仍可读取（护栏仅对非超管）");
    }

    private Long createDevice(String sn, long siteId, String token) {
        ResponseEntity<Map> resp = post("/api/devices", Map.of(
                "siteId", siteId, "productId", productId, "sn", sn, "name", "归属测试设备"), token);
        assertEquals(0, code(resp), "创建设备应成功: " + resp.getBody());
        return ((Number) ((Map<String, Object>) resp.getBody().get("data")).get("id")).longValue();
    }

    private Long siteOf(Long deviceId) {
        return jdbcTemplate.queryForObject("SELECT site_id FROM device_instance WHERE id = ?", Long.class, deviceId);
    }
}
