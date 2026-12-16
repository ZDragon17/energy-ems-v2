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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置值门禁阻断命令下发的回归。
 *
 * <p>联锁条件与设备能力上下文都存在领域模型里（domain_object），命令下发前由
 * CommandGuard 判定：不满足时拒绝下发且不写命令日志；条件满足后放行到既有下发链路。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ControlInterlockCommandIT extends AccessITBase {

    private static final long SITE_ID = 9811L;
    private static final long DEVICE_ID = 98111L;
    private static final String ADMIN_PASSWORD = "admin123";

    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '联锁站点', 'factory', 1, 0)", SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, "
                        + "protocol, status, deleted) "
                        + "VALUES (?, 1, ?, 1, 'INTERLOCK-SN-1', '联锁测试设备', 'mqtt', "
                        + "'online', 0)", DEVICE_ID, SITE_ID);
        adminToken = login("admin", ADMIN_PASSWORD);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM device_command_log WHERE device_id = ?", DEVICE_ID);
        jdbcTemplate.update("DELETE FROM domain_object WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", DEVICE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);
    }

    @Test
    @DisplayName("联锁不满足时命令被拒且不留命令日志，条件满足后放行")
    void interlockBlocksAndAllowsCommand() {
        createInterlock();
        createCapability("open");

        Map<String, Object> command = Map.of(
                "functionCode", "setChargePower", "params", "{\"power\":100}");
        ResponseEntity<Map> blocked = post("/api/devices/" + DEVICE_ID + "/command",
                command, adminToken);
        assertEquals(409, code(blocked));
        Integer logs = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_command_log WHERE device_id = ?", Integer.class, DEVICE_ID);
        assertEquals(0, logs, "联锁拒绝不得留下命令日志");

        createCapability("closed");
        ResponseEntity<Map> allowed = post("/api/devices/" + DEVICE_ID + "/command",
                command, adminToken);
        assertNotEquals(409, code(allowed), "联锁满足后不应再被联锁门禁拒绝");
    }

    @Test
    void configuredRuleWithoutFieldBlocksCommandWithRuleCode() {
        createInterlock();
        // Simulate a legacy row written before the API enforced required attributes.
        assertEquals(1, jdbcTemplate.update("""
                UPDATE domain_object SET attributes = attributes - 'field'
                WHERE site_id = ? AND code = 'IL-GRID-SWITCH'
                """, SITE_ID));
        var blocked = post("/api/devices/" + DEVICE_ID + "/command",
                Map.of("functionCode", "setChargePower", "params", "{\"power\":100}"), adminToken);
        assertEquals(409, code(blocked));
        assertTrue(blocked.getBody().toString().contains("IL-GRID-SWITCH"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_command_log WHERE device_id = ?", Integer.class, DEVICE_ID));
    }

    private void createInterlock() {
        createInterlock(Map.of(
                "field", "gridSwitch",
                "operator", "equals",
                "expected", "closed",
                "action", "block"));
    }

    private void createInterlock(Map<String, Object> attributes) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("siteId", SITE_ID);
        body.put("domain", "control");
        body.put("objectType", "interlock");
        body.put("code", "IL-GRID-SWITCH");
        body.put("name", "并网点开关联锁");
        body.put("attributes", attributes);
        assertEquals(0, code(post("/api/enterprise/objects", body, adminToken)));
    }

    private void createCapability(String gridSwitch) {
        Map<String, Object> attributes = Map.of(
                "deviceId", DEVICE_ID,
                "gridSwitch", gridSwitch);
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("siteId", SITE_ID);
        body.put("domain", "control");
        body.put("objectType", "device_capability");
        body.put("code", "CAP-" + gridSwitch);
        body.put("name", "设备能力 " + gridSwitch);
        body.put("attributes", attributes);
        jdbcTemplate.update("DELETE FROM domain_object WHERE site_id = ? AND code = ?",
                SITE_ID, "CAP-" + gridSwitch);
        assertEquals(0, code(post("/api/enterprise/objects", body, adminToken)));
    }
}
