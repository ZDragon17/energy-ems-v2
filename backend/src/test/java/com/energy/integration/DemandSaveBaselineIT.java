package com.energy.integration;

import com.energy.common.context.TenantContext;
import com.energy.revenue.calc.TelemetryRevenueInput;
import com.energy.revenue.service.TelemetryRevenueInputAssembler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 需量节省基线口径：基线 = 逐 15 分钟桶（电表读数 + PCS 放电出力 − PCS 充电出力）取最大，
 * 节省 = 基线最大需量 − 实际最大需量（独立租户 / 站点 / 电表 / PCS，直接装配器入口）。
 *
 * <p>PCS 出力取 dischargeKwh/chargeKwh 逐拍增量（桶内电量 × 4 = kW），不依赖 activePower 正负号。
 * 需量单价 38 元/kW（fixture 的 tariff_demand）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DemandSaveBaselineIT extends AbstractIT {

    private static final LocalDate DAY = LocalDate.of(2026, 6, 10);
    private static final double PRICE_PER_KW = 38;

    @Autowired
    private TelemetryRevenueInputAssembler assembler;

    private Long tenantId, siteId, schemeId;
    private String suffix, meterSn, pcsSn;
    private final List<String> serials = new ArrayList<>();

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString();
        tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, "IT-DEM-" + suffix);
        siteId = jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                Long.class, tenantId, "IT-DEM-" + suffix);
        schemeId = jdbcTemplate.queryForObject("INSERT INTO tariff_scheme (tenant_id, site_id, name, mode, effective_date) "
                + "VALUES (?, ?, ?, 'tou', DATE '2026-01-01') RETURNING id", Long.class, tenantId, siteId, "IT-DEM-" + suffix);
        jdbcTemplate.update("INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                + "(?, 'valley', '00:00'::time, '08:00'::time, 0.2), (?, 'peak', '08:00'::time, '12:00'::time, 1.0), "
                + "(?, 'flat', '12:00'::time, '24:00'::time, 0.5)", schemeId, schemeId, schemeId);
        jdbcTemplate.update("INSERT INTO tariff_demand (scheme_id, price_per_kw, demand_type) VALUES (?, ?, 'max')",
                schemeId, new BigDecimal((int) PRICE_PER_KW));
        meterSn = "IT-DEM-M-" + suffix;
        pcsSn = "IT-DEM-P-" + suffix;
        createDevice("meter", meterSn);
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        for (String sn : serials) {
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
            jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", sn);
        }
        jdbcTemplate.update("DELETE FROM tariff_demand WHERE scheme_id = ?", schemeId);
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id = ?", schemeId);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id = ?", schemeId);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
    }

    @Test
    void dischargeAtThePeakBucketIsAddedBackToTheBaseline() {
        createDevice("pcs", pcsSn);
        // 无储能负荷：全天 100kW，10:00 桶 200kW；PCS 10:00 桶放 50kW（12.5kWh）→ 电表读 150
        seedMeter(b -> b == bucket(10, 0) ? 150 : 100);
        pcs("dischargeKwh", 10, 0, "12.5");
        // 03:00 桶充 40kW（10kWh）→ 电表读 140；基线 100，不抬高最大值
        pcs("chargeKwh", 3, 0, "10");
        seedMeterAt(3, 0, 140);

        TelemetryRevenueInput in = assembler.assemble(siteId, DAY);

        assertEquals(50.0, in.demandSaveKwh(), 0.001, "基线 200 − 实际 150");
        assertEquals(0, new BigDecimal((int) PRICE_PER_KW).compareTo(in.demandPricePerKw()));
    }

    @Test
    void withoutPcsOutputBaselineEqualsActualAndSavingIsZero() {
        createDevice("pcs", pcsSn);
        seedMeter(b -> b == bucket(10, 0) ? 150 : 100);

        assertEquals(0.0, assembler.assemble(siteId, DAY).demandSaveKwh(), 0.001);
    }

    @Test
    void chargingAtThePeakBucketIsSubtractedAndNeverYieldsNegativeSaving() {
        createDevice("pcs", pcsSn);
        // 无储能负荷 100kW；10:00 桶充 50kW（12.5kWh）→ 电表读 150；基线 100 < 实际 150
        seedMeter(b -> b == bucket(10, 0) ? 150 : 100);
        pcs("chargeKwh", 10, 0, "12.5");

        assertEquals(0.0, assembler.assemble(siteId, DAY).demandSaveKwh(), 0.001, "充电压低基线，不能反向抬出节省");
    }

    @Test
    void dischargeInAnotherBucketDoesNotShaveThePeak() {
        createDevice("pcs", pcsSn);
        // 实际峰值在 10:00（电表 200，PCS 没放）；PCS 14:00 桶放 50kW 时电表只有 50，基线该桶 100
        seedMeter(b -> b == bucket(10, 0) ? 200 : b == bucket(14, 0) ? 50 : 100);
        pcs("dischargeKwh", 14, 0, "12.5");

        assertEquals(0.0, assembler.assemble(siteId, DAY).demandSaveKwh(), 0.001,
                "按桶对齐相加；若把全天最大放电直接加到最大电表读数会虚报 50kW");
    }

    private static int bucket(int hour, int minute) {
        return (hour * 60 + minute) / 15;
    }

    /** 全天 96 个 15 分钟桶，每桶一拍（取桶起点）。 */
    private void seedMeter(IntToDoubleFunction kwOfBucket) {
        List<Object[]> rows = new ArrayList<>();
        for (int b = 0; b < 96; b++) {
            LocalDateTime t = DAY.atStartOfDay().plusMinutes(15L * b);
            rows.add(new Object[]{Timestamp.valueOf(t), meterSn, "activePower", BigDecimal.valueOf(kwOfBucket.applyAsDouble(b))});
        }
        jdbcTemplate.batchUpdate("INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?)", rows);
    }

    private void seedMeterAt(int hour, int minute, double kw) {
        jdbcTemplate.update("UPDATE device_telemetry SET value = ? WHERE device_sn = ? AND metric = 'activePower' AND time = ?",
                BigDecimal.valueOf(kw), meterSn, Timestamp.valueOf(DAY.atTime(hour, minute)));
    }

    private void pcs(String metric, int hour, int minute, String kwh) {
        jdbcTemplate.update("INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?)",
                Timestamp.valueOf(DAY.atTime(hour, minute)), pcsSn, metric, new BigDecimal(kwh));
    }

    private void createDevice(String category, String sn) {
        serials.add(sn);
        Long productId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_template WHERE category = ? AND deleted = 0 ORDER BY id LIMIT 1", Long.class, category);
        jdbcTemplate.update("INSERT INTO device_instance (tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                + "VALUES (?, ?, ?, ?, ?, 'mqtt', 'online', 0)", tenantId, siteId, productId, sn, sn);
    }
}
