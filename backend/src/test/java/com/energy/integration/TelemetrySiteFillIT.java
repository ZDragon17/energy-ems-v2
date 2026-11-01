package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * device_telemetry 站点归属回归：INSERT 不带 site_id 时，
 * 触发器 trg_fill_telemetry_site 按 SN 反填所属站点。
 *
 * <p>历史背景：V8 曾在此叠加 RLS 策略断言，但 app.current_site_id 在应用层
 * 从未被设置（策略从未过滤过任何行），V17 已摘除 RLS（多租户隔离由应用层
 * TenantContext fail-closed 承担），本类只保留仍然有效的触发器行为。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TelemetrySiteFillIT extends AbstractIT {

    private static final String SN_SITE_200 = "DEMO-MTR-001"; // 站点 200（V4 种子电表）

    /**
     * INSERT 不带 site_id：触发器按 SN 反填。
     */
    @Test
    void insertTriggerFillsSiteId() {
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'siteFillProbe'", SN_SITE_200);
        jdbcTemplate.update(
                "INSERT INTO device_telemetry (time, device_sn, metric, value) VALUES (now(), ?, 'siteFillProbe', 1)",
                SN_SITE_200);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT site_id FROM device_telemetry WHERE device_sn = ? AND metric = 'siteFillProbe'", SN_SITE_200);
        assertEquals(1, rows.size());
        assertEquals(200L, ((Number) rows.get(0).get("site_id")).longValue(),
                "触发器应按 SN 反填 site_id");
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'siteFillProbe'", SN_SITE_200);
    }
}
