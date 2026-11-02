package com.energy.integration;

import com.energy.billing.service.ITariffComputeService;
import com.energy.billing.service.TouComputeResult;
import com.energy.billing.service.impl.MockTariffComputeServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 计费对账集成测试（W8 验收，卡点1）：同一份电表种子数据下，
 * 真实计费（遥测聚合 + DB 费率）结果必须与手算基准一致，并列出与旧 Mock 的差异表供业务核对。
 *
 * <p>种子口径：电表 importKwh 每小时恒增 10 kWh（00:00=100 起步，24 个整点读数），
 * activePower 恒 42.5 kW。费率走 V2 种子默认方案（site_id=0，深圳分时）：
 * 峰 1.05（09-12,14-19 共 8h）、平 0.65（08-09,12-14,19-24 共 8h）、谷 0.30（00-08 共 8h）、需量 38 元/kW。</p>
 *
 * <p>Wave C 新口径（增量归属读数时间所在桶）：整点读数下每段增量归属后一小时——
 * 峰 = hour9..11,14..18 各 10 = 80；平 = hour8,12,13,19..23 共 8 桶，
 * 其中 hour23 额外承接次日 00:00 读数增量 = 90；谷 = hour1..7 = 70（hour0 首读数为基线）。
 * 总电量 240 守恒；与旧口径（80/80/80/160.00）差异 = 归属平移，进对账差异表。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TariffReconciliationIT extends AbstractIT {

    private static final long SITE_ID = 9401L;
    private static final long DEVICE_ID = 9401L;
    private static final long PRODUCT_METER_ID = 3L; // V2 种子：智能电表
    private static final LocalDate DATE = LocalDate.of(2026, 10, 1);
    private static final String SN = "RECON" + "-METER-001";

    @Autowired
    @Qualifier("telemetryTariffComputeServiceImpl")
    private ITariffComputeService realCompute;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", DEVICE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);

        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '对账站点', 'factory', 1, 0)",
                SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, ?, '对账电表', 'mqtt', 'online', 0)",
                DEVICE_ID, SITE_ID, PRODUCT_METER_ID, SN);

        // 电表累计读数：00:00=100，每小时 +10（25 个整点含 24:00）
        for (int h = 0; h <= 24; h++) {
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'importKwh', ?)",
                    java.sql.Timestamp.valueOf(DATE.atStartOfDay().plusHours(h)), SN,
                    new BigDecimal(100L + 10L * h));
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'activePower', ?)",
                    java.sql.Timestamp.valueOf(DATE.atStartOfDay().plusHours(h)), SN,
                    new BigDecimal("42.5"));
        }
    }

    /**
     * 对账：真实结果 = Wave C 新口径手算基准；与旧口径/Mock 的差异打印成表供业务核对。
     */
    @Test
    void realComputeMatchesHandCalculation() {
        TouComputeResult real = realCompute.compute(SITE_ID, DATE);
        TouComputeResult mock = new MockTariffComputeServiceImpl().compute(SITE_ID, DATE);

        // 手算基准（Wave C 新口径，增量归属读数时间所在桶）：峰 80 / 平 90 / 谷 70
        BigDecimal expectEnergyFee = new BigDecimal("80").multiply(new BigDecimal("1.05"))
                .add(new BigDecimal("90").multiply(new BigDecimal("0.65")))
                .add(new BigDecimal("70").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP); // 163.50
        // 旧口径基准（归属区间起点桶，末桶不接次日 00:00 增量）：80/80/80 → 160.00
        BigDecimal oldEnergyFee = new BigDecimal("80").multiply(new BigDecimal("1.05"))
                .add(new BigDecimal("80").multiply(new BigDecimal("0.65")))
                .add(new BigDecimal("80").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP); // 160.00

        System.out.println("========== 计费对账差异表（W8 + Wave C 口径修正） ==========");
        System.out.printf("口径        | %-14s | %-14s | %-14s%n", "真实(新口径)", "旧口径手算", "旧Mock(硬编码)");
        System.out.printf("峰 kWh      | %-14s | %-14s | %-14s%n", real.peakKwh(), 80, mock.peakKwh());
        System.out.printf("平 kWh      | %-14s | %-14s | %-14s%n", real.flatKwh(), 80, mock.flatKwh());
        System.out.printf("谷 kWh      | %-14s | %-14s | %-14s%n", real.valleyKwh(), 80, mock.valleyKwh());
        System.out.printf("电度电费    | %-14s | %-14s | %-14s%n", real.energyFee(), oldEnergyFee, mock.energyFee());
        System.out.printf("最大需量kW  | %-14s | %-14s | %-14s%n", real.maxDemandKw(), 42.5, mock.maxDemandKw());
        System.out.printf("需量单价    | %-14s | %-14s | %-14s%n", real.demandPricePerKw(), 38, mock.demandPricePerKw());
        System.out.println("==========================================");

        assertEquals(80, real.peakKwh(), 0.001, "峰电量应为 80（8h × 10kWh，归属平移后仍 8 桶）");
        assertEquals(90, real.flatKwh(), 0.001, "平电量应为 90（8 桶 + hour23 承接次日 00:00 增量）");
        assertEquals(70, real.valleyKwh(), 0.001, "谷电量应为 70（hour0 为基线不产增量）");
        assertEquals(0, real.energyFee().compareTo(expectEnergyFee), "电度电费应为 163.50（新口径）");
        assertEquals(42.5, real.maxDemandKw(), 0.001, "最大需量应为 activePower 峰值 42.5");
        assertEquals(0, real.demandPricePerKw().compareTo(new BigDecimal("38")), "需量电价应读 DB 的 38");
    }
}
