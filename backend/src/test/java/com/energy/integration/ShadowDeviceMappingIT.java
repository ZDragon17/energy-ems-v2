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
 * 影子设备映射层回归（V95）：对账主数据的建/解析/改/停闭环 + 守卫回归。
 *
 * <p>影子结算对账的设备维度主数据：外部系统编号 → 平台设备。回归覆盖：
 * 创建/resolve/list/update/retire 全闭环、active 唯一性 409、
 * 设备不归属站点 400、停用态不可改 409、停用后同编号可重建。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ShadowDeviceMappingIT extends AccessITBase {

    private static final long SITE_ID = 9601L;
    private static final long DEVICE_ID = 96001L;
    private static final long OTHER_SITE_ID = 9602L;
    private static final long OTHER_DEVICE_ID = 96002L;
    private static final long PRODUCT_ID = 1L;
    private static final String SN = "SHADOW-MAP-001";
    private static final String SOURCE_SYSTEM = "shadow-vendor-a";
    private static final String EXTERNAL_ID = "MTR-000111";

    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '影子映射站点A', 'factory', 1, 0)", SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '影子映射站点B', 'factory', 1, 0)", OTHER_SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, ?, '影子映射PCS', 'modbus', 'online', 0)",
                DEVICE_ID, SITE_ID, PRODUCT_ID, SN);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, 'SHADOW-MAP-002', '影子映射充电桩', 'ocpp', 'online', 0)",
                OTHER_DEVICE_ID, OTHER_SITE_ID, PRODUCT_ID);
        adminToken = login("admin", "admin123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM shadow_device_mapping WHERE site_id IN (?, ?)", SITE_ID, OTHER_SITE_ID);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id IN (?, ?)", DEVICE_ID, OTHER_DEVICE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_ID, OTHER_SITE_ID);
    }

    private Map<String, Object> body(Object siteId, Object deviceId, String externalId, String scope) {
        return Map.of(
                "siteId", siteId,
                "deviceId", deviceId,
                "sourceSystem", SOURCE_SYSTEM,
                "externalDeviceId", externalId,
                "dataScope", scope,
                "effectiveFrom", "2026-06-01",
                "effectiveTo", "2026-06-30",
                "note", "影子结算对账映射");
    }

    private int create(Map<String, Object> payload) {
        ResponseEntity<Map> resp = post("/api/revenue/shadow-device-mappings", payload, adminToken);
        return code(resp);
    }

    @Test
    @DisplayName("创建 → resolve → list → update → retire 全闭环")
    void fullLifecycle() {
        assertEquals(0, create(body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy")), "创建应成功");

        ResponseEntity<Map> resolved = get("/api/revenue/shadow-device-mappings/resolve?sourceSystem="
                + SOURCE_SYSTEM + "&externalDeviceId=" + EXTERNAL_ID + "&dataScope=energy", adminToken);
        assertEquals(0, code(resolved));
        Map<?, ?> mapping = (Map<?, ?>) resolved.getBody().get("data");
        assertNotNull(mapping);
        assertEquals(DEVICE_ID, ((Number) mapping.get("deviceId")).longValue());
        assertEquals("active", mapping.get("status"));

        ResponseEntity<Map> listed = get(
                "/api/revenue/shadow-device-mappings?siteId=" + SITE_ID + "&page=1&size=20", adminToken);
        assertEquals(0, code(listed));
        Map<?, ?> page = (Map<?, ?>) listed.getBody().get("data");
        assertEquals(1L, ((Number) page.get("total")).longValue());

        ResponseEntity<Map> updated = put("/api/revenue/shadow-device-mappings/"
                + mapping.get("id"), body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy"), adminToken);
        assertEquals(0, code(updated));

        ResponseEntity<Map> retired = post("/api/revenue/shadow-device-mappings/"
                + mapping.get("id") + "/retire", Map.of(), adminToken);
        assertEquals(0, code(retired));
        assertEquals("retired", ((Map<?, ?>) retired.getBody().get("data")).get("status"));

        // 停用后同编号可重建（部分唯一索引只约束 active）
        assertEquals(0, create(body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy")), "停用后应可重建");
        // 停用态不可再改
        ResponseEntity<Map> staleList = get("/api/revenue/shadow-device-mappings?siteId="
                + SITE_ID + "&page=1&size=20", adminToken);
        assertEquals(2L, ((Number) ((Map<?, ?>) staleList.getBody().get("data")).get("total")).longValue());
        long retiredId = ((Number) ((Map<?, ?>) retired.getBody().get("data")).get("id")).longValue();
        assertEquals(409, code(put("/api/revenue/shadow-device-mappings/" + retiredId,
                body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy"), adminToken)));
    }

    @Test
    @DisplayName("同编号同口径重复创建 → 409")
    void duplicateActiveRejected() {
        assertEquals(0, create(body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy")));
        assertEquals(409, create(body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy")));
    }

    @Test
    @DisplayName("设备不归属站点 → 400")
    void deviceSiteMismatchRejected() {
        assertEquals(400, create(body(OTHER_SITE_ID, DEVICE_ID, EXTERNAL_ID, "energy")));
    }

    @Test
    @DisplayName("非法 dataScope → 400；参数校验不影响正常口径并存")
    void dataScopeWhitelist() {
        assertEquals(400, create(body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "unknown-scope")));
        assertEquals(0, create(body(SITE_ID, DEVICE_ID, EXTERNAL_ID, "demand")));
        assertTrue(code(get("/api/revenue/shadow-device-mappings/resolve?sourceSystem="
                + SOURCE_SYSTEM + "&externalDeviceId=" + EXTERNAL_ID + "&dataScope=demand", adminToken)) == 0);
    }
}
