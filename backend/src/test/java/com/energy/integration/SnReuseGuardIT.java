package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SN 软删复用守卫回归：device_telemetry / 账单明细只按 device_sn 归属（无租户列），
 * uq_device_instance_sn 只约束未删行——软删设备的 SN 一旦可被他人重建，
 * 新设备将按 SN 读到旧设备的全部历史（跨租户数据泄漏 + 账单归属漂移）。
 * 回归：create / update 改 SN 的查重必须含软删行（assertSnUsable 原生 SQL）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SnReuseGuardIT extends AccessITBase {

    private static final String SN = "IT-SNREUSE-DEV";

    private String adminToken;
    private Long productId;
    private Long siteId;
    private Long deviceId;

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
        jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id = ?", deviceId);
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", SN);
    }

    @Test
    @DisplayName("软删设备的 SN 不可被 create 重建，也不可经 update 挂到别的设备")
    void softDeletedSnBlocksReuse() {
        adminToken = login("admin", "admin123");
        productId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_template ORDER BY id LIMIT 1", Long.class);
        siteId = jdbcTemplate.queryForObject(
                "SELECT id FROM site WHERE tenant_id = 1 AND deleted = 0 ORDER BY id LIMIT 1", Long.class);

        // 造一台带历史遥测的设备，然后软删（deleted=1，行还在，SN 占用仍在）
        deviceId = createDevice();
        jdbcTemplate.update(
                "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (now(), ?, 'activePower', 1.0)", SN);
        ResponseEntity<Map> deleted = restTemplate.exchange("/api/devices/" + deviceId,
                HttpMethod.DELETE, new HttpEntity<>(bearer(adminToken)), Map.class);
        assertEquals(0, code(deleted), "软删应成功: " + deleted.getBody());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_instance WHERE sn = ? AND deleted = 1", Integer.class, SN),
                "软删行应仍在库中（SN 仍被占用）");

        // 软删后按 SN 重建 → 409（而非放行后继承旧遥测）
        ResponseEntity<Map> recreate = post("/api/devices", Map.of(
                "siteId", siteId, "productId", productId, "sn", SN, "name", "复用软删SN"), adminToken);
        assertEquals(409, code(recreate), "软删 SN 复用应 409: " + recreate.getBody());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_instance WHERE sn = ? AND deleted = 0", Integer.class, SN),
                "拒绝后不应存在活跃行");

        // 另一台活跃设备改成该 SN → 同样 409
        String otherSn = SN + "-B";
        try {
            ResponseEntity<Map> other = post("/api/devices", Map.of(
                    "siteId", siteId, "productId", productId, "sn", otherSn, "name", "改名设备"), adminToken);
            assertEquals(0, code(other), "另一台应可创建: " + other.getBody());
            Long otherId = ((Number) ((Map<String, Object>) other.getBody().get("data")).get("id")).longValue();
            jdbcTemplate.update("DELETE FROM device_lifecycle_event WHERE device_id = ?", otherId);

            ResponseEntity<Map> rename = put("/api/devices/" + otherId, Map.of(
                    "siteId", siteId, "productId", productId, "sn", SN, "name", "改成软删SN"), adminToken);
            assertEquals(409, code(rename), "update 改成软删 SN 应 409: " + rename.getBody());
            assertEquals(otherSn, jdbcTemplate.queryForObject(
                    "SELECT sn FROM device_instance WHERE id = ?", String.class, otherId), "拒绝后 SN 保持原样");
        } finally {
            jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", otherSn);
        }
    }

    @Test
    @DisplayName("无遥测的软删 SN 同样占用（守卫先于查重，不依赖遥测存在）")
    void softDeletedSnWithoutTelemetryAlsoBlocked() {
        adminToken = login("admin", "admin123");
        productId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_template ORDER BY id LIMIT 1", Long.class);
        siteId = jdbcTemplate.queryForObject(
                "SELECT id FROM site WHERE tenant_id = 1 AND deleted = 0 ORDER BY id LIMIT 1", Long.class);

        deviceId = createDevice();
        restTemplate.exchange("/api/devices/" + deviceId,
                HttpMethod.DELETE, new HttpEntity<>(bearer(adminToken)), Map.class);

        // 没有任何 device_telemetry 行，SN 仍不可复用（归属清洗需走数据迁移流程）
        ResponseEntity<Map> recreate = post("/api/devices", Map.of(
                "siteId", siteId, "productId", productId, "sn", SN, "name", "无遥测复用"), adminToken);
        assertTrue(code(recreate) == 409, "无遥测软删 SN 也应 409: " + recreate.getBody());
    }

    private Long createDevice() {
        ResponseEntity<Map> resp = post("/api/devices", Map.of(
                "siteId", siteId, "productId", productId, "sn", SN, "name", "SN 复用守卫设备"), adminToken);
        assertEquals(0, code(resp), "创建设备应成功: " + resp.getBody());
        return ((Number) ((Map<String, Object>) resp.getBody().get("data")).get("id")).longValue();
    }
}
