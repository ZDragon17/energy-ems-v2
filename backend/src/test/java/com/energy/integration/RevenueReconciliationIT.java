package com.energy.integration;

import com.energy.revenue.entity.RevenueDaily;
import com.energy.revenue.service.RevenueService;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.FileWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 收益对账集成测试（G4 验收，卡点1——口径待业务签字，非已批准）。
 *
 * <p>同一份遥测种子下，真实收益（遥测聚合 + DB 费率）必须与手算基准一致，
 * 并打印与旧 mock 的差异表供业务核对。</p>
 *
 * <p>种子口径（与 V4 演示种子同构）：</p>
 * <ul>
 *   <li>PCS chargeKwh：谷段 0-7 时每小时 55 kWh → 440 kWh；</li>
 *   <li>PCS dischargeKwh：峰段 9-11、14-18 时每小时 50 kWh → 400 kWh；</li>
 *   <li>充电桩 chargingPower：10/11/16/17/20/21 时每小时 50 kW → 300 kWh；</li>
 *   <li>费率：站点自建方案（峰 1.05 / 谷 0.30），不走 site_id=0 默认方案。</li>
 * </ul>
 *
 * <p>手算基准：套利 = 400×1.05 − 440×0.30 = 288.00；需量节省 = 0（无基线口径）；
 * 充电电费 = 300×0.80 = 240.00；服务费 = 300×0.60 = 180.00；合计 708.00。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Slf4j
class RevenueReconciliationIT extends AbstractIT {

    private static final long SITE_ID = 9501L;
    private static final long EMPTY_SITE_ID = 9502L;
    private static final long NOPRICE_SITE_ID = 9503L;
    // 复审 T-01：V35 生产演示种子占用 device_instance 9500-9502（V4 的 9xxx 测试独占段被
    // 单方面破坏），测试设备 id 移到 99xxxx 段（与 BillPaymentIT USER=990001 同族约定），
    // 避免每次 IT 运行把 V35 演示设备 DELETE 掉
    private static final long NOPRICE_CHARGER_ID = 990003L;
    private static final String NOPRICE_CHARGER_SN = "REVCON-CHG-003";
    private static final long PCS_DEVICE_ID = 990001L;
    private static final long CHARGER_DEVICE_ID = 990002L;
    private static final long SCHEME_ID = 9501L;
    private static final long PRODUCT_PCS_ID = 1L;    // V2 种子：储能 PCS
    private static final long PRODUCT_CHARGER_ID = 4L; // V2 种子：直流充电桩
    private static final LocalDate DATE = LocalDate.of(2026, 10, 15);
    private static final LocalDate DENSE_DATE = LocalDate.of(2026, 10, 16);
    private static final String PCS_SN = "REVCON-PCS-001";
    private static final String CHARGER_SN = "REVCON-CHG-001";

    @Autowired
    private RevenueService revenueService;

    @BeforeEach
    void setUp() {
        // 幂等清理（95xx 段，避开其他测试）
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn IN (?, ?)", PCS_SN, CHARGER_SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id IN (?, ?)", PCS_DEVICE_ID, CHARGER_DEVICE_ID);
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id = ?", SCHEME_ID);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id = ?", SCHEME_ID);
        jdbcTemplate.update("DELETE FROM revenue_daily WHERE site_id IN (?, ?)", SITE_ID, EMPTY_SITE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_ID, EMPTY_SITE_ID);
        // Wave C：充电定价种子（evcs_pricing，V14 建表）——对账站点配 0.80/0.60（等价旧常量口径）
        jdbcTemplate.update("DELETE FROM evcs_pricing WHERE site_id IN (?, ?, ?)",
                SITE_ID, EMPTY_SITE_ID, NOPRICE_SITE_ID);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", NOPRICE_CHARGER_SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", NOPRICE_CHARGER_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", NOPRICE_SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO evcs_pricing (tenant_id, site_id, energy_price, service_price, effective_date, enabled) "
                        + "VALUES (1, ?, 0.8000, 0.6000, '2026-01-01', 1)", SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '无定价站点', 'factory', 1, 0)",
                NOPRICE_SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, ?, '无定价充电桩', 'mqtt', 'online', 0)",
                NOPRICE_CHARGER_ID, NOPRICE_SITE_ID, PRODUCT_CHARGER_ID, NOPRICE_CHARGER_SN);
        // 无定价站点充电桩：10 时 50kW 一拍（50 kWh 电量，单价按 0 计）
        jdbcTemplate.update(
                "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'chargingPower', ?)",
                Timestamp.valueOf(DATE.atStartOfDay().plusHours(10)), NOPRICE_CHARGER_SN, new BigDecimal("50"));

        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '收益对账站点', 'factory', 1, 0)",
                SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '空站点(无设备)', 'factory', 1, 0)",
                EMPTY_SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, ?, '对账PCS', 'modbus', 'online', 0)",
                PCS_DEVICE_ID, SITE_ID, PRODUCT_PCS_ID, PCS_SN);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, ?, '对账充电桩', 'mqtt', 'online', 0)",
                CHARGER_DEVICE_ID, SITE_ID, PRODUCT_CHARGER_ID, CHARGER_SN);

        // 站点自建费率方案：峰 1.05（09-12,14-19）/ 谷 0.30（00-08）/ 平 0.65（其余）
        jdbcTemplate.update(
                "INSERT INTO tariff_scheme (id, tenant_id, site_id, name, mode, effective_date) "
                        + "VALUES (?, 1, ?, '收益对账方案', 'tou', '2026-01-01')",
                SCHEME_ID, SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                        + "(?, 'peak',   '09:00', '12:00', 1.0500), "
                        + "(?, 'peak',   '14:00', '19:00', 1.0500), "
                        + "(?, 'flat',   '08:00', '09:00', 0.6500), "
                        + "(?, 'flat',   '12:00', '14:00', 0.6500), "
                        + "(?, 'flat',   '19:00', '24:00', 0.6500), "
                        + "(?, 'valley', '00:00', '08:00', 0.3000)",
                SCHEME_ID, SCHEME_ID, SCHEME_ID, SCHEME_ID, SCHEME_ID, SCHEME_ID);

        // PCS 遥测：谷充 0-7 时每小时 55 kWh；峰放 9-11/14-18 时每小时 50 kWh
        for (int h = 0; h < 24; h++) {
            Timestamp ts = Timestamp.valueOf(DATE.atStartOfDay().plusHours(h));
            double charge = h < 8 ? 55.0 : 0.0;
            double discharge = (h >= 9 && h <= 11) || (h >= 14 && h <= 18) ? 50.0 : 0.0;
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'chargeKwh', ?)",
                    ts, PCS_SN, new BigDecimal(String.valueOf(charge)));
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'dischargeKwh', ?)",
                    ts, PCS_SN, new BigDecimal(String.valueOf(discharge)));
        }

        // 充电桩遥测：10/11/16/17/20/21 时每小时 50 kW（×1h = 50 kWh，共 300）
        for (int h = 0; h < 24; h++) {
            double p = (h == 10 || h == 11 || h == 16 || h == 17 || h == 20 || h == 21) ? 50.0 : 0.0;
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'chargingPower', ?)",
                    Timestamp.valueOf(DATE.atStartOfDay().plusHours(h)), CHARGER_SN, new BigDecimal(String.valueOf(p)));
        }
    }

    /**
     * 对账：真实结果 = 手算基准；旧 Mock 差异打印成表供业务核对（口径待业务签字）。
     */
    @Test
    void realRevenueMatchesHandCalculation() {
        RevenueDaily real = revenueService.calculateDaily(SITE_ID, DATE);

        // 手算基准（待业务签字）
        BigDecimal expectArbitrage = new BigDecimal("400").multiply(new BigDecimal("1.05"))
                .subtract(new BigDecimal("440").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP); // 288.00
        BigDecimal expectChargeFee = new BigDecimal("300").multiply(new BigDecimal("0.80"))
                .setScale(2, RoundingMode.HALF_UP); // 240.00
        BigDecimal expectServiceFee = new BigDecimal("300").multiply(new BigDecimal("0.60"))
                .setScale(2, RoundingMode.HALF_UP); // 180.00
        BigDecimal expectTotal = expectArbitrage.add(expectChargeFee).add(expectServiceFee); // 708.00

        // 旧 mock 输入（RevenueService 旧版硬编码）：谷充120@0.30 峰放100@1.20
        // 需量 (800-650)×38 充电 300@0.80/0.60
        BigDecimal mockArbitrage = new BigDecimal("100").multiply(new BigDecimal("1.20"))
                .subtract(new BigDecimal("120").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP); // 84.00
        BigDecimal mockDemandSave = new BigDecimal("800").subtract(new BigDecimal("650"))
                .multiply(new BigDecimal("38")); // 5700.00
        BigDecimal mockChargeFee = new BigDecimal("240.00");
        BigDecimal mockServiceFee = new BigDecimal("180.00");
        BigDecimal mockTotal = mockArbitrage.add(mockDemandSave).add(mockChargeFee).add(mockServiceFee); // 6204.00

        System.out.println("========== 收益对账差异表（G4，待业务签字） ==========");
        System.out.printf("口径          | %-14s | %-14s | %-14s%n", "真实(遥测+DB费率)", "旧Mock(硬编码)", "手算基准");
        System.out.printf("谷充电量kWh   | %-14s | %-14s | %-14s%n", 440, 120, 440);
        System.out.printf("峰放电量kWh   | %-14s | %-14s | %-14s%n", 400, 100, 400);
        System.out.printf("充电量kWh     | %-14s | %-14s | %-14s%n", 300, 300, 300);
        System.out.printf("峰谷套利(元)  | %-14s | %-14s | %-14s%n", real.getArbitrageFee(), mockArbitrage, expectArbitrage);
        System.out.printf("需量节省(元)  | %-14s | %-14s | %-14s%n", real.getDemandSaveFee(), mockDemandSave, 0);
        System.out.printf("充电电费(元)  | %-14s | %-14s | %-14s%n", real.getChargeFee(), mockChargeFee, expectChargeFee);
        System.out.printf("服务费(元)    | %-14s | %-14s | %-14s%n", real.getServiceFee(), mockServiceFee, expectServiceFee);
        System.out.printf("合计(元)      | %-14s | %-14s | %-14s%n", real.getTotal(), mockTotal, expectTotal);
        System.out.println("======================================================");

        // 落盘差异表供 CI 产出（Phase 2）
        String diffPath = "target/revenue-reconciliation-diff.txt";
        try (FileWriter fw = new FileWriter(diffPath)) {
            fw.write("========== 收益对账差异表（G4，待业务签字） ==========\n");
            fw.write(String.format("口径          | %-14s | %-14s | %-14s%n", "真实(遥测+DB费率)", "旧Mock(硬编码)", "手算基准"));
            fw.write(String.format("谷充电量kWh   | %-14s | %-14s | %-14s%n", 440, 120, 440));
            fw.write(String.format("峰放电量kWh   | %-14s | %-14s | %-14s%n", 400, 100, 400));
            fw.write(String.format("充电量kWh     | %-14s | %-14s | %-14s%n", 300, 300, 300));
            fw.write(String.format("峰谷套利(元)  | %-14s | %-14s | %-14s%n", real.getArbitrageFee(), mockArbitrage, expectArbitrage));
            fw.write(String.format("需量节省(元)  | %-14s | %-14s | %-14s%n", real.getDemandSaveFee(), mockDemandSave, 0));
            fw.write(String.format("充电电费(元)  | %-14s | %-14s | %-14s%n", real.getChargeFee(), mockChargeFee, expectChargeFee));
            fw.write(String.format("服务费(元)    | %-14s | %-14s | %-14s%n", real.getServiceFee(), mockServiceFee, expectServiceFee));
            fw.write(String.format("合计(元)      | %-14s | %-14s | %-14s%n", real.getTotal(), mockTotal, expectTotal));
            fw.write("======================================================\n");
        } catch (IOException e) {
            log.warn("差异表写入失败: {}", e.getMessage());
        }

        assertEquals(0, real.getArbitrageFee().compareTo(expectArbitrage), "套利应为 288.00（峰放收入-谷充成本）");
        assertEquals(0, real.getDemandSaveFee().compareTo(BigDecimal.ZERO), "需量节省应为 0（无基线口径，防虚报）");
        assertEquals(0, real.getChargeFee().compareTo(expectChargeFee), "充电电费应为 240.00（evcs_pricing 0.80）");
        assertEquals(0, real.getServiceFee().compareTo(expectServiceFee), "服务费应为 180.00（evcs_pricing 0.60）");
        assertEquals(0, real.getTotal().compareTo(expectTotal), "合计应为 708.00");
    }

    /**
     * 复审 B-1 口径：套利只统计 TOU 窗口内的电量——峰段（10 时）充电不计入谷充成本。
     *
     * <p>种子：在正常谷充 440 之外，10 时（峰段）追加 100 kWh 充电。旧口径（全天电量
     * 套谷价）会把套利拉低 30 元（100×0.30 计入成本）；新口径只认谷段窗口内的增量，
     * 套利仍为 288.00。</p>
     */
    @Test
    void should_ignoreChargeOutsideValleyWindow_when_peakingHourCharging() {
        // 峰段 10 时充电 100 kWh（谷段为 00:00-08:00，该拍不在窗口内）
        jdbcTemplate.update(
                "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'chargeKwh', ?)",
                Timestamp.valueOf(DATE.atTime(10, 0)), PCS_SN, new BigDecimal("100"));

        RevenueDaily real = revenueService.calculateDaily(SITE_ID, DATE);

        // 套利仍 = 400×1.05 − 440×0.30 = 288.00；窗口外充电不计成本
        BigDecimal expectArbitrage = new BigDecimal("400").multiply(new BigDecimal("1.05"))
                .subtract(new BigDecimal("440").multiply(new BigDecimal("0.30")))
                .setScale(2, RoundingMode.HALF_UP);
        assertEquals(0, real.getArbitrageFee().compareTo(expectArbitrage),
                "峰段充电不应按谷价计入成本（B-1 窗口化）");
    }

    /**
     * 复审 LC-02 口径（数据感知守卫）：当日原始遥测缺失且历史收益非零时，重算必须 422
     * 拒绝——raw 已被 V71 保留策略清理（或当日无遥测），delete-then-insert 会把正确历史
     * 清零。有遥测（含走查夹具旧账期数据）则放行，全零历史写全零行无害。
     */
    @Test
    void should_rejectRecalc_when_overwritingNonzeroWithoutTelemetry() {
        LocalDate oldDate = LocalDate.now().minusDays(200);
        jdbcTemplate.update("DELETE FROM revenue_daily WHERE site_id = ? AND revenue_date = ?",
                SITE_ID, java.sql.Date.valueOf(oldDate));
        jdbcTemplate.update(
                "INSERT INTO revenue_daily (tenant_id, site_id, revenue_date, arbitrage_fee, "
                        + "demand_save_fee, charge_fee, service_fee, total) "
                        + "VALUES (1, ?, ?, 10.00, 0, 0, 0, 10.00)",
                SITE_ID, java.sql.Date.valueOf(oldDate));
        try {
            com.energy.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                    com.energy.common.exception.BusinessException.class,
                    () -> revenueService.calculateDaily(SITE_ID, oldDate));

            org.junit.jupiter.api.Assertions.assertEquals(422, ex.getCode());
            org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("非零历史收益"), ex.getMessage());
        } finally {
            jdbcTemplate.update("DELETE FROM revenue_daily WHERE site_id = ? AND revenue_date = ?",
                    SITE_ID, java.sql.Date.valueOf(oldDate));
        }
    }

    @Test
    void should_rejectRecalc_when_periodLocked() {
        // 复审 X-01/W4-03：封账月收益不可重写（电费链三道闸的对称闸）
        LocalDate d = LocalDate.now().minusDays(3);
        java.sql.Date start = java.sql.Date.valueOf(d.withDayOfMonth(1));
        java.sql.Date end = java.sql.Date.valueOf(d.withDayOfMonth(1).plusMonths(1).minusDays(1));
        jdbcTemplate.update(
                "INSERT INTO billing_period (tenant_id, site_id, period_type, period_start, period_end, status) "
                        + "VALUES (1, ?, 'natural_month', ?, ?, 'locked')", SITE_ID, start, end);
        try {
            com.energy.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                    com.energy.common.exception.BusinessException.class,
                    () -> revenueService.calculateDaily(SITE_ID, d));
            org.junit.jupiter.api.Assertions.assertEquals(409, ex.getCode());
            org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("封账"), ex.getMessage());
        } finally {
            jdbcTemplate.update("DELETE FROM billing_period WHERE site_id = ? AND status = 'locked' "
                    + "AND period_start = ?", SITE_ID, start);
        }
    }

    @Test
    void should_allowRecalc_when_telemetryStillPresent() {
        LocalDate oldDate = LocalDate.now().minusDays(200);
        // 当日有遥测（走查夹具形态）：数据感知守卫放行正常重算
        jdbcTemplate.update(
                "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'soc', ?)",
                Timestamp.valueOf(oldDate.atTime(10, 0)), PCS_SN, new BigDecimal("50"));
        try {
            RevenueDaily d = org.junit.jupiter.api.Assertions
                    .assertDoesNotThrow(() -> revenueService.calculateDaily(SITE_ID, oldDate));
            org.junit.jupiter.api.Assertions.assertNotNull(d.getId(), "有遥测的旧账期重算应正常落库");
        } finally {
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND time >= ? AND time < ?",
                    PCS_SN, Timestamp.valueOf(oldDate.atStartOfDay()), Timestamp.valueOf(oldDate.plusDays(1).atStartOfDay()));
        }
    }

    /**
     * Wave C 口径：chargingPower 30s 采样下逐小时 AVG×1h 不放大。
     *
     * <p>种子：DENSE_DATE 10 时恒 50kW，每 30s 一拍（120 拍）。旧口径 SUM×1h 会得
     * 6000 kWh（放大 120 倍）；新口径 AVG×1h = 50 kWh → 电费 40.00 / 服务费 30.00。</p>
     */
    @Test
    void should_notAmplify_when_denseSampling() {
        for (int i = 0; i < 120; i++) {
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'chargingPower', ?)",
                    Timestamp.valueOf(DENSE_DATE.atTime(10, 0).plusSeconds(30L * i)),
                    CHARGER_SN, new BigDecimal("50"));
        }

        RevenueDaily d = revenueService.calculateDaily(SITE_ID, DENSE_DATE);

        // 充电量 = AVG(50)×1h = 50 kWh（不是 SUM 6000）
        assertEquals(0, new BigDecimal("40.00").compareTo(d.getChargeFee()), "电费=50×0.80=40（30s 采样不放大）");
        assertEquals(0, new BigDecimal("30.00").compareTo(d.getServiceFee()), "服务费=50×0.60=30");
    }

    /**
     * Wave C 口径：站点在账期日当天无生效的 evcs_pricing 定价 → 充电电费/服务费按 0 计（宁可少计）。
     */
    @Test
    void should_zeroChargeRevenue_when_noPricingRow() {
        RevenueDaily d = revenueService.calculateDaily(NOPRICE_SITE_ID, DATE);

        assertEquals(0, BigDecimal.ZERO.compareTo(d.getChargeFee()), "无定价行电费按 0");
        assertEquals(0, BigDecimal.ZERO.compareTo(d.getServiceFee()), "无定价行服务费按 0");
        assertEquals(0, BigDecimal.ZERO.compareTo(d.getTotal()), "无定价行合计按 0");
    }

    /**
     * 边界：站点无任何设备/遥测 → 各分项回退 0（宁可少计不可多计），不抛异常。
     */
    @Test
    void should_returnAllZero_when_siteHasNoTelemetry() {
        RevenueDaily d = revenueService.calculateDaily(EMPTY_SITE_ID, DATE);

        assertNotNull(d.getId(), "空站点也应落一条全零收益记录");
        assertEquals(0, d.getArbitrageFee().compareTo(BigDecimal.ZERO));
        assertEquals(0, d.getDemandSaveFee().compareTo(BigDecimal.ZERO));
        assertEquals(0, d.getChargeFee().compareTo(BigDecimal.ZERO));
        assertEquals(0, d.getServiceFee().compareTo(BigDecimal.ZERO));
        assertEquals(0, d.getTotal().compareTo(BigDecimal.ZERO));
    }
}
