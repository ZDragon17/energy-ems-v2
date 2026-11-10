package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V5 时序聚合底座回归（M1.1 验收）：
 * 兜底路径（Zonky 纯 PG14）下 hourly/daily 物化视图存在、刷新函数可用、
 * 聚合数值与原表直查一致；两路径（TS 连续聚合 / PG 物化视图）暴露同名对象，
 * 上层查询层无需感知差异。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TelemetryAggregationIT extends AbstractIT {

    private static final String SN = "V5AGG-PCS-001";

    /**
     * 种子 3 小时 chargeKwh（10/20/30），验证 hourly SUM 与原表逐时一致、daily SUM 为总量。
     */
    @Test
    void hourlyAndDailyAggMatchRawQuery() {
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
        jdbcTemplate.update(
                "INSERT INTO device_telemetry (time, device_sn, metric, value) VALUES "
                        + "(now() - INTERVAL '3 hours', ?, 'chargeKwh', 10), "
                        + "(now() - INTERVAL '2 hours', ?, 'chargeKwh', 20), "
                        + "(now() - INTERVAL '1 hour', ?, 'chargeKwh', 30)",
                SN, SN, SN);

        // 刷新兜底路径物化视图（TS 路径下此函数为空操作，连续聚合由调度刷新）
        jdbcTemplate.execute("SELECT refresh_telemetry_aggs()");

        // hourly：3 个桶，各自 SUM 与原表一致
        List<Map<String, Object>> hourly = jdbcTemplate.queryForList(
                "SELECT bucket, sum_value FROM hourly_telemetry_agg "
                        + "WHERE device_sn = ? AND metric = 'chargeKwh' ORDER BY bucket", SN);
        assertEquals(3, hourly.size(), "hourly 应有 3 个桶");
        assertEquals(10.0, ((Number) hourly.get(0).get("sum_value")).doubleValue(), 1e-9);
        assertEquals(20.0, ((Number) hourly.get(1).get("sum_value")).doubleValue(), 1e-9);
        assertEquals(30.0, ((Number) hourly.get(2).get("sum_value")).doubleValue(), 1e-9);

        // daily：1 个桶，SUM = 60（与原表直查一致）
        Double rawSum = jdbcTemplate.queryForObject(
                "SELECT SUM(value) FROM device_telemetry WHERE device_sn = ? AND metric = 'chargeKwh'",
                Double.class, SN);
        List<Map<String, Object>> daily = jdbcTemplate.queryForList(
                "SELECT day, sum_value FROM daily_telemetry_agg "
                        + "WHERE device_sn = ? AND metric = 'chargeKwh'", SN);
        assertFalse(daily.isEmpty(), "daily 应至少 1 个桶");
        double dailySum = daily.stream().mapToDouble(r -> ((Number) r.get("sum_value")).doubleValue()).sum();
        assertEquals(rawSum, dailySum, 1e-9, "daily 聚合应与原表直查一致");

        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
        jdbcTemplate.execute("SELECT refresh_telemetry_aggs()");
    }

    /**
     * V4 演示种子数据经聚合后非空（迁移后既有数据可被聚合层读到，不是空视图）。
     */
    @Test
    void v4SeedDataAggregated() {
        jdbcTemplate.execute("SELECT refresh_telemetry_aggs()");
        Long hourlyRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM hourly_telemetry_agg", Long.class);
        assertTrue(hourlyRows != null && hourlyRows > 0, "hourly 聚合应有 V4 种子数据");
    }
}
