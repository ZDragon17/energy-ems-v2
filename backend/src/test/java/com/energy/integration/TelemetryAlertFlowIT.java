package com.energy.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 遥测上报 → 时序落库 → 告警评估 全链路测试。
 *
 * <p>TelemetryService.report() 在遥测落库后自动触发告警责任链；
 * 本测试只发一次 POST，断言时序与告警两侧都产生记录。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TelemetryAlertFlowIT extends AbstractIT {

    private static final String TEST_SN = "TEST-001";
    private static final long TEST_SITE_ID = 9001L;
    private static final long TEST_DEVICE_ID = 9001L;

    /** 登录后拿到的 token，复用给后续受保护接口 */
    private String token;

    /** 预置数据：站点 + 设备实例 + 高温告警规则（testTemperature > 80 触发 urgent）。 */
    @BeforeEach
    void setUp() {
        // 清理本测试残留（按固定 ID 删除）
        jdbcTemplate.update("DELETE FROM alert_rule WHERE id >= 9000");
        jdbcTemplate.update("DELETE FROM alert_record WHERE rule_id >= 9000");
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", TEST_SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", TEST_DEVICE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", TEST_SITE_ID);

        // 站点
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, ?, 'factory', 1, 0)",
                TEST_SITE_ID, "告警测试站点");

        // 设备实例（product_id=1 来自种子数据：储能 PCS）
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, 1, ?, '测试PCS', 'mqtt', 'offline', 0)",
                TEST_DEVICE_ID, TEST_SITE_ID, TEST_SN);

        // 告警规则：testTemperature > 80 → urgent
        // metric 用测试独占指标：V14 种子的全局 temperature>45 规则会与本规则的
        // 首条命中顺序产生竞争（ThresholdNode 命中第一条即中断），独占指标保证
        // 本测试只断言自己预置的规则
        jdbcTemplate.update(
                "INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, message_tpl, enabled) "
                        + "VALUES (9000, 1, NULL, NULL, 'testTemperature', 'gt', 80, 'urgent', '电芯高温告警：{metric}={value}', 1)");

        // 登录拿 token（其余受保护接口用）；遥测上报改走设备 API-Key（P1-3 语义）
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"admin\",\"password\":\"admin123\"}", h), Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        this.token = (String) data.get("token");
        assertNotNull(token, "预置登录失败");

        // 为测试设备签发 API-Key（HTTP 遥测直连必须持设备密钥且归属上报 SN）
        this.deviceKey = apiKeyService.issueForDevice(TEST_DEVICE_ID);
    }

    @Autowired
    private com.energy.iot.auth.DeviceApiKeyService apiKeyService;

    /** 测试设备的明文 API-Key（设备身份，替代用户 token 上报遥测） */
    private String deviceKey;

    /**
     * 上报 95℃ 温度 → device_telemetry 有记录 → alert_record 自动产生 urgent 告警。
     */
    @Test
    void telemetryPersistsAndFiresUrgentAlert() throws InterruptedException {
        // 1. 上报遥测（告警链由 report() 自动触发，无需手动评估）
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Authorization", "Bearer " + deviceKey);
        String body = "{\"sn\":\"" + TEST_SN + "\",\"metric\":\"testTemperature\",\"value\":95}";
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/devices/telemetry", HttpMethod.POST,
                new HttpEntity<>(body, h), Map.class);
        assertEquals(0, resp.getBody().get("code"), "遥测上报应成功");

        // 2. 断言 device_telemetry 有记录（批量落库为异步，轮询等待冲刷）
        Integer count = pollCount(
                "SELECT COUNT(*) FROM device_telemetry WHERE device_sn = ? AND metric = ? AND value = ?",
                TEST_SN, "testTemperature", new BigDecimal("95.0000"));
        assertNotNull(count);
        assertTrue(count >= 1, "device_telemetry 应至少有一条 TEST-001 / temperature=95 的记录");

        // 3. 断言 alert_record 自动产生一条 urgent 高温告警
        Integer alertCount = pollCount(
                "SELECT COUNT(*) FROM alert_record WHERE rule_id = 9000 AND level = 'urgent' AND status = 'active'");
        assertNotNull(alertCount);
        assertEquals(1, alertCount, "应恰好产生一条 urgent 高温告警（同规则 active 不重复触发）");
    }

    /**
     * 轮询查询计数（最长 5 秒），适配遥测批量异步落库。
     */
    private Integer pollCount(String sql, Object... args) throws InterruptedException {
        for (int i = 0; i < 25; i++) {
            Integer v = jdbcTemplate.queryForObject(sql, Integer.class, args);
            if (v != null && v > 0) {
                return v;
            }
            Thread.sleep(200);
        }
        return 0;
    }
}

