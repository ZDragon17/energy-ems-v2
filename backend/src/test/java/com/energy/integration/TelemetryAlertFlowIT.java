package com.energy.integration;

import com.energy.common.support.ClusterSignals;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 遥测上报 → 时序落库 → 告警评估 全链路测试。
 *
 * <p>TelemetryService.report() 在遥测落库后自动触发告警责任链；
 * 本测试只发一次 POST，断言时序与告警两侧都产生记录。</p>
 * <p>另覆盖喂给告警链的规则配置语义：匹配顺序、更新清空可空列、新建规则的排序基线。</p>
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
        jdbcTemplate.update("DELETE FROM work_order_event_outbox WHERE site_id = ?", TEST_SITE_ID);
        jdbcTemplate.update("DELETE FROM work_order_event WHERE order_id IN (SELECT id FROM work_order WHERE site_id = ?)",
                TEST_SITE_ID);
        jdbcTemplate.update("DELETE FROM work_order WHERE site_id = ?", TEST_SITE_ID);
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
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.ALERT_RULE, "*");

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

    @Autowired
    private ClusterSignals clusterSignals;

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
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE site_id = ?",
                Integer.class, TEST_SITE_ID), "旧规则默认需要人工转单");
    }

    /**
     * 匹配顺序（命中即停，ThresholdNode.MATCH_ORDER）：同一指标下站点规则优先于「全部站点」兜底规则，
     * 即使兜底规则 sort 更小。上报 testSoc=12 同时满足 全部站点 testSoc&lt;20 与 本站 testSoc&lt;15
     * → 只应产生站点规则的告警。
     */
    @Test
    void siteRuleTakesPrecedenceOverGlobalFallback() throws InterruptedException {
        jdbcTemplate.update(
                "INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, message_tpl, enabled, sort) "
                        + "VALUES (9001, 1, NULL, NULL, 'testSoc', 'lt', 20, 'urgent', '全部站点 SOC 过低', 1, 0), "
                        + "(9002, 1, ?, NULL, 'testSoc', 'lt', 15, 'important', '本站 SOC 过低', 1, 99)",
                TEST_SITE_ID);

        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Authorization", "Bearer " + deviceKey);
        String body = "{\"sn\":\"" + TEST_SN + "\",\"metric\":\"testSoc\",\"value\":12}";
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/devices/telemetry", HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
        assertEquals(0, resp.getBody().get("code"), "遥测上报应成功");

        Integer siteAlerts = pollCount(
                "SELECT COUNT(*) FROM alert_record WHERE rule_id = 9002 AND level = 'important' AND status = 'active'");
        assertEquals(1, siteAlerts, "站点规则应优先命中");
        Integer globalAlerts = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alert_record WHERE rule_id = 9001", Integer.class);
        assertEquals(0, globalAlerts, "命中即停：「全部站点」兜底规则不应再产生告警");
    }

    /**
     * 更新规则可清空可空列：站点/设备/文案省略 = 改为全部站点/全部设备/默认文案。
     * 回归：updateById 默认跳过 null，曾导致画板「拖到全部站点」与抽屉清空站点静默失效。
     */
    @Test
    void updateClearsSiteDeviceAndTemplate() {
        jdbcTemplate.update(
                "INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, message_tpl, enabled) "
                        + "VALUES (9003, 1, ?, ?, 'testClear', 'gt', 1, 'info', '旧文案', 1)",
                TEST_SITE_ID, TEST_DEVICE_ID);

        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Authorization", "Bearer " + token);
        String body = "{\"metric\":\"testClear\",\"op\":\"gt\",\"threshold\":1,\"level\":\"info\",\"enabled\":1}";
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/alert/rules/9003", HttpMethod.PUT, new HttpEntity<>(body, h), Map.class);
        assertEquals(0, resp.getBody().get("code"), "更新应成功");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT site_id, device_id, message_tpl, metric FROM alert_rule WHERE id = 9003");
        assertNull(row.get("site_id"), "站点应被清空为全部站点");
        assertNull(row.get("device_id"), "设备应被清空为全部设备");
        assertNull(row.get("message_tpl"), "文案应被清空为默认文案");
        assertEquals("testClear", row.get("metric"), "非空列不受影响");
    }

    /**
     * 新建规则排到本租户末尾：sort 基线只看本租户。
     * 回归：max(sort) 查询曾不带 tenant_id，其他租户的大 sort 会把本租户新规则的序号顶到远处。
     */
    @Test
    void createAppendsAfterOwnTenantRulesOnly() {
        try {
            jdbcTemplate.update(
                    "INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, enabled, sort) "
                            + "VALUES (9004, 2, NULL, NULL, 'testCreateSort', 'gt', 1, 'info', 1, 100000)");
            Integer expected = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(sort), -1) + 1 FROM alert_rule WHERE tenant_id = 1", Integer.class);

            HttpHeaders h = new HttpHeaders();
            h.setContentType(MediaType.APPLICATION_JSON);
            h.set("Authorization", "Bearer " + token);
            String body = "{\"metric\":\"testCreateSort\",\"op\":\"gt\",\"threshold\":1,\"level\":\"info\",\"enabled\":1}";
            ResponseEntity<Map> resp = restTemplate.exchange(
                    "/api/alert/rules", HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
            assertEquals(0, resp.getBody().get("code"), "新建应成功");
            @SuppressWarnings("unchecked")
            Map<String, Object> created = (Map<String, Object>) resp.getBody().get("data");
            Integer sort = jdbcTemplate.queryForObject(
                    "SELECT sort FROM alert_rule WHERE id = ?", Integer.class, ((Number) created.get("id")).longValue());
            assertEquals(expected, sort, "新规则应排在本租户末尾，不受其他租户 sort 影响");
        } finally {
            // 经 REST 新建的规则 id 来自序列（不在 setUp 的 id >= 9000 清理范围内），按专属指标清掉
            jdbcTemplate.update("DELETE FROM alert_rule WHERE metric = 'testCreateSort'");
        }
    }

    /**
     * 确认→持续越限→值回落恢复→再越限 全闭环（批次 A 回归）：
     * ack 仅表示人已知晓，仍属未恢复；确认后持续越限不重复建单；正常值回落自动恢复
     * 且保留 ackTime；恢复后再次越限生成新告警。断言全部按落库证据轮询，不用固定 sleep。
     */
    @Test
    void ackedAlertStaysUnrecoveredAndRecoversKeepingAckTime() throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.setBearerAuth(token);
        String rule = "{\"siteId\":9001,\"metric\":\"testTemperature\",\"op\":\"gt\",\"threshold\":80,"
                + "\"level\":\"urgent\",\"autoWorkOrder\":true}";
        assertEquals(0, restTemplate.exchange("/api/alert/rules/9000", HttpMethod.PUT,
                new HttpEntity<>(rule, h), Map.class).getBody().get("code"));

        // 1) 高温 95 → 告警 A（active）
        postTemperature(95);
        Long alertId = pollId("SELECT id FROM alert_record WHERE rule_id = 9000 AND status IN ('active','ack')");
        assertNotNull(alertId, "高温遥测应产生告警");
        Long autoOrderId = jdbcTemplate.queryForObject("""
                SELECT id FROM work_order WHERE alert_record_id = ? AND site_id = ? AND tenant_id = 1
                    AND status = 'open' AND priority = 'urgent' AND assignee_id IS NULL AND create_by IS NULL
                """, Long.class, alertId, TEST_SITE_ID);
        assertNotNull(autoOrderId);
        Map<?, ?> transfer = restTemplate.exchange("/api/work-orders/from-alert/" + alertId, HttpMethod.POST,
                new HttpEntity<>(h), Map.class).getBody();
        assertEquals(0, transfer.get("code"));
        assertEquals(autoOrderId.longValue(), ((Number) ((Map<?, ?>) transfer.get("data")).get("id")).longValue());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM work_order_event WHERE order_id = ? AND action = 'create' AND operator_id IS NULL
                """, Integer.class, autoOrderId));

        // 2) 人工确认 A → status=ack，ackTime 落库
        ResponseEntity<Map> ackResp = restTemplate.exchange(
                "/api/alert/records/" + alertId + "/ack", HttpMethod.POST,
                new HttpEntity<>(h), Map.class);
        assertEquals(0, ackResp.getBody().get("code"), "确认告警应成功");
        pollUntilTrue(() -> "ack".equals(jdbcTemplate.queryForObject(
                "SELECT status FROM alert_record WHERE id = ?", String.class, alertId)));
        java.time.LocalDateTime ackTime = jdbcTemplate.queryForObject(
                "SELECT ack_time FROM alert_record WHERE id = ?", java.time.LocalDateTime.class, alertId);
        assertNotNull(ackTime, "确认成功后应写入 ackTime");

        // 3) 持续高温：遥测确实冲刷落库（第二帧 95 入库），但同规则不新建告警
        postTemperature(95);
        pollUntilTrue(() -> jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM device_telemetry WHERE device_sn = ? AND metric = 'testTemperature' "
                        + "AND value::numeric = 95", Integer.class, TEST_SN) >= 2);
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alert_record WHERE rule_id = 9000", Integer.class),
                "确认后持续越限不得重复建单");
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE alert_record_id = ?",
                Integer.class, alertId));

        // 4) 正常值 25 回落 → A 自动恢复，写 recoverTime，保留 ackTime
        postTemperature(25);
        pollUntilTrue(() -> "recovered".equals(jdbcTemplate.queryForObject(
                "SELECT status FROM alert_record WHERE id = ?", String.class, alertId))
                && Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                        "SELECT recover_time IS NOT NULL FROM alert_record WHERE id = ?",
                        Boolean.class, alertId)));
        assertEquals(ackTime, jdbcTemplate.queryForObject(
                "SELECT ack_time FROM alert_record WHERE id = ?", java.time.LocalDateTime.class, alertId),
                "恢复不得丢失确认时间");

        // 5) 再次高温 → 去重解除，生成新告警 B（A 保持 recovered）
        postTemperature(95);
        pollUntilTrue(() -> jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alert_record WHERE rule_id = 9000 AND status = 'active'",
                Integer.class) == 1);
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alert_record WHERE rule_id = 9000", Integer.class),
                "恢复后再次越限应产生新记录，旧记录保持 recovered");
        assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM work_order WHERE site_id = ?",
                Integer.class, TEST_SITE_ID));
    }

    /** 经设备 API-Key 上报一帧 testTemperature 遥测（异步冲刷落库） */
    private void postTemperature(int value) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Authorization", "Bearer " + deviceKey);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/devices/telemetry", HttpMethod.POST,
                new HttpEntity<>("{\"sn\":\"" + TEST_SN + "\",\"metric\":\"testTemperature\",\"value\":" + value + "}", h),
                Map.class);
        assertEquals(0, resp.getBody().get("code"), "遥测上报应成功");
    }

    /**
     * 轮询查询单值（最长 5 秒）。空结果视为"尚未出现"，继续轮询而非抛
     * EmptyResultDataAccessException（单值 queryForObject 空结果直接抛异常，
     * 会把"异步链路尚未完成"误判为用例失败）。
     */
    private Long pollId(String sql, Object... args) throws InterruptedException {
        for (int i = 0; i < 25; i++) {
            List<Long> vs = jdbcTemplate.queryForList(sql, Long.class, args);
            if (!vs.isEmpty() && vs.get(0) != null) {
                return vs.get(0);
            }
            Thread.sleep(200);
        }
        return null;
    }

    /** 轮询条件成立（最长 5 秒），不成立则失败——用于「总数仍为 1」类稳定断言 */
    private void pollUntilTrue(java.util.function.Supplier<Boolean> probe) throws InterruptedException {
        for (int i = 0; i < 25; i++) {
            if (Boolean.TRUE.equals(probe.get())) {
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("5s 内断言条件未成立");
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

