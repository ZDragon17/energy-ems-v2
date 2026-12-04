package com.energy.integration;

import com.energy.billing.engine.BillingPeriodService;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 1 反证测试（十维度走查维度 1/4）：计量摄入完整性的两条红线。
 *
 * <p>①遥测幂等（V86 uk_telemetry_frame）：同一 (sn, metric, time) 重发不产生第二行，
 *   否则 507 重试会让账单双倍计费；
 * ②封账守卫（V87 telemetry_drop_log）：当月该站点有丢弃帧时 lockMonth 抛 409，
 *   撤销该守卫（清空 drop_log）后同一账期可正常封账——证明守卫是有效的而非摆设。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=14", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TelemetryIngestIntegrityIT extends AbstractIT {

    private static final long SITE_ID = 97101L;
    private static final String SN = "IT-DROP-" + System.nanoTime();
    private final YearMonth month = YearMonth.of(2026, 11);

    @Autowired
    private BillingPeriodService periodService;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted, create_time) "
                        + "VALUES (?, 1, ?, 'factory', 1, 0, ?)",
                SITE_ID, "IT-计量完整性-" + UUID.randomUUID(), Timestamp.valueOf(LocalDateTime.now()));
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(java.util.Set.of(SITE_ID));
        TenantContext.setCrossTenant(false);
    }

    @AfterEach
    void tearDown() {
        clean();
        TenantContext.clear();
    }

    private void clean() {
        jdbcTemplate.update("DELETE FROM telemetry_drop_log WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM billing_period WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", SN);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);
    }

    @Test
    @DisplayName("①幂等：完全相同的帧重发只落一行；同刻不同读数须保留（不误杀）")
    void telemetryFrameIsIdempotentOnRedelivery() {
        String sql = "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (device_sn, metric, time, value) DO NOTHING";
        Timestamp ts = Timestamp.valueOf(LocalDateTime.of(2026, 11, 15, 10, 0));
        jdbcTemplate.update(sql, ts, SN, "importKwh", new java.math.BigDecimal("1.5"));
        // 模拟上游重发完全相同的帧（507 重试）
        jdbcTemplate.update(sql, ts, SN, "importKwh", new java.math.BigDecimal("1.5"));

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM device_telemetry WHERE device_sn = ? AND metric = ? AND time = ?",
                Integer.class, SN, "importKwh", ts);
        assertEquals(1, rows, "完全相同的重发帧必须被唯一索引去重，否则金额双倍计费");

        // 同刻同指标但不同读数是合法的（峰段追加充电场景），不能被唯一索引误杀
        jdbcTemplate.update(sql, ts, SN, "importKwh", new java.math.BigDecimal("2.5"));
        Integer afterExtra = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM device_telemetry WHERE device_sn = ? AND metric = ? AND time = ?",
                Integer.class, SN, "importKwh", ts);
        assertEquals(2, afterExtra, "同刻不同读数须保留，唯一键含 value 才能兼容该语义");
    }

    @Test
    void telemetryWithReusedSerialUsesTheActiveDeviceSite() {
        jdbcTemplate.update("""
                INSERT INTO device_instance(tenant_id, site_id, product_id, name, sn, deleted)
                VALUES (1, 1, (SELECT min(id) FROM product_template), 'Retired meter', ?, 1),
                       (1, ?, (SELECT min(id) FROM product_template), 'Active meter', ?, 0)
                """, SN, SITE_ID, SN);
        jdbcTemplate.update("""
                INSERT INTO device_telemetry(time, device_sn, metric, value)
                VALUES ('2026-11-15 00:00:00', ?, 'activePower', 75)
                """, SN);

        assertEquals(SITE_ID, jdbcTemplate.queryForObject(
                "SELECT site_id FROM device_telemetry WHERE device_sn = ?", Long.class, SN));
    }

    @Test
    @DisplayName("②封账守卫：有丢弃帧拒绝封账（409），清除后同一账期可封（反证有效）")
    void closeBlockedWhenDropsPresentAndPassesAfterCleared() {
        jdbcTemplate.update(
                "INSERT INTO telemetry_drop_log(site_id, drop_date, dropped, updated_at) VALUES (?, ?, ?, now())",
                SITE_ID, Date.valueOf(month.atDay(5)), 3L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> periodService.lockMonth(SITE_ID, month));
        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("3"), "错误信息应带丢弃帧数便于运维定位");

        // 反证：撤销"数据缺口"（模拟补齐计量后），同一账期可正常封账
        jdbcTemplate.update("DELETE FROM telemetry_drop_log WHERE site_id = ?", SITE_ID);
        var period = periodService.lockMonth(SITE_ID, month);
        assertEquals("locked", period.getStatus());
    }
}
