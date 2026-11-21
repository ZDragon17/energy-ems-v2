package com.energy.integration;

import com.energy.billing.service.ITariffComputeService;
import com.energy.billing.service.TouComputeResult;
import com.energy.billing.service.impl.MockTariffComputeServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 计费对账集成测试（W8 验收，卡点1）：同一份电表种子数据下，
 * 真实计费（遥测区间分配 + DB 费率）结果必须与手算基准一致，并列出与旧 Mock 的差异表供业务核对。
 *
 * <p>种子口径：电表 importKwh 每小时恒增 10 kWh（00:00=100 起步，25 个整点含次日 00:00），
 * activePower 恒 42.5 kW。费率走 V2 种子默认方案（site_id=0，深圳分时）：
 * 峰 1.05（09-12,14-19 共 8h）、平 0.65（08-09,12-14,19-24 共 8h）、谷 0.30（00-08 共 8h）。</p>
 *
 * <p>F4 获批口径：每对相邻读数（整点差 1h）的 10 kWh 按真实区间归属到该小时，
 * 不折叠桶、不外推：峰 8h×10=80、平 8h×10=80、谷 8h×10=80，总电量 240 守恒，
 * 电度电费 = 80×1.05 + 80×0.65 + 80×0.30 = 160.00。
 * 旧基准 163.50（增量归属读数所在桶、hour23 承接次日增量）已被业务确认作废。</p>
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
     * 对账：真实结果 = F4 获批手算基准；与旧错误基准/Mock 的差异打印成表供业务核对。
     */
    @Test
    void realComputeMatchesHandCalculation() {
        TouComputeResult real = realCompute.compute(SITE_ID, DATE);
        TouComputeResult mock = new MockTariffComputeServiceImpl().compute(SITE_ID, DATE);

        // 手算基准（F4：相邻区间按时长分配）：峰 80 / 平 80 / 谷 80，总 240 kWh
        BigDecimal expectEnergyFee = new BigDecimal("80").multiply(new BigDecimal("1.05"))
                .add(new BigDecimal("80").multiply(new BigDecimal("0.65")))
                .add(new BigDecimal("80").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP); // 160.00
        // 旧错误基准（增量归属读数所在桶，hour23 承接次日 00:00 增量）：80/90/70 → 163.50
        BigDecimal oldWrongEnergyFee = new BigDecimal("80").multiply(new BigDecimal("1.05"))
                .add(new BigDecimal("90").multiply(new BigDecimal("0.65")))
                .add(new BigDecimal("70").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP); // 163.50

        System.out.println("========== 计费对账差异表（W8 + F4 口径修正） ==========");
        System.out.printf("口径        | %-14s | %-14s | %-14s%n", "真实(F4新口径)", "旧错误基准", "旧Mock(硬编码)");
        System.out.printf("峰 kWh      | %-14s | %-14s | %-14s%n", real.peakKwh(), 80, mock.peakKwh());
        System.out.printf("平 kWh      | %-14s | %-14s | %-14s%n", real.flatKwh(), 90, mock.flatKwh());
        System.out.printf("谷 kWh      | %-14s | %-14s | %-14s%n", real.valleyKwh(), 70, mock.valleyKwh());
        System.out.printf("电度电费    | %-14s | %-14s | %-14s%n", real.energyFee(), oldWrongEnergyFee, mock.energyFee());
        System.out.printf("最大功率kW  | %-14s | %-14s | %-14s%n", real.maxDemandKw(), 42.5, mock.maxDemandKw());
        System.out.println("==========================================");

        assertEquals(80, real.peakKwh(), 0.001, "峰电量应为 80（8h × 10kWh）");
        assertEquals(80, real.flatKwh(), 0.001, "平电量应为 80（8h × 10kWh，不外推/不错桶）");
        assertEquals(80, real.valleyKwh(), 0.001, "谷电量应为 80（00-08 共 8h，含 hour0 真实区间）");
        assertEquals(0, real.energyFee().compareTo(expectEnergyFee), "电度电费应为 160.00（F4 获批手算值）");
        assertEquals(42.5, real.maxDemandKw(), 0.001, "当日最大功率观测应为 activePower 峰值 42.5（日单不计费）");
        assertEquals(0, real.demandPricePerKw().compareTo(new BigDecimal("38")), "需量价字段应读 DB 的 38（仅观测）");
    }
}
