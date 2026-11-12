package com.energy.revenue.calc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link TelemetryRevenueCalculator} 单元测试（纯 BigDecimal 输入输出）。
 *
 * <p>覆盖：典型套利 + 充电收入、全零输入、负价差兜底、充电定价无配置路径。
 * 金额口径待业务签字确认，此处仅锁定「公式实现与文档口径一致」。</p>
 */
class TelemetryRevenueCalculatorTest {

    private final TelemetryRevenueCalculator calc = new TelemetryRevenueCalculator();

    /** 演示单价（等价旧常量 0.80/0.60，现已改为 evcs_pricing 行级传入） */
    private static final BigDecimal ENERGY_PRICE = new BigDecimal("0.80");
    private static final BigDecimal SERVICE_PRICE = new BigDecimal("0.60");

    @Test
    @DisplayName("典型输入：谷充440峰放400套利288 + 充电315kWh电费252服务费189")
    void should_calculateBreakdown_when_typicalTelemetry() {
        // 套利 = 400×1.05 − 440×0.30 = 420 − 132 = 288.00
        TelemetryRevenueInput input = new TelemetryRevenueInput(
                440.0, 400.0,
                new BigDecimal("0.30"), new BigDecimal("1.05"),
                315.0, ENERGY_PRICE, SERVICE_PRICE);
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(input);

        assertEquals(0, new BigDecimal("288.00").compareTo(r.arbitrageFee()));
        assertEquals(0, new BigDecimal("0.00").compareTo(r.demandSaveFee()));
        // 充电电费 = 315 × 0.80 = 252.00；服务费 = 315 × 0.60 = 189.00
        assertEquals(0, new BigDecimal("252.00").compareTo(r.chargeFee()));
        assertEquals(0, new BigDecimal("189.00").compareTo(r.serviceFee()));
        assertEquals(0, new BigDecimal("729.00").compareTo(r.total()));
    }

    @Test
    @DisplayName("全零输入（无遥测/无方案/无充电定价）：各分项与合计均为 0")
    void should_returnAllZero_when_emptyInput() {
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(TelemetryRevenueInput.empty());

        assertEquals(0, BigDecimal.ZERO.compareTo(r.arbitrageFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.demandSaveFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.chargeFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.serviceFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.total()));
    }

    @Test
    @DisplayName("价差倒挂：套利按 0，充电收入照常")
    void should_zeroArbitrage_when_priceSpreadNegative() {
        // 谷价 1.05 充 100、峰价 0.30 放 50：净 = 15 − 105 < 0 → 0
        TelemetryRevenueInput input = new TelemetryRevenueInput(
                100.0, 50.0,
                new BigDecimal("1.05"), new BigDecimal("0.30"),
                100.0, ENERGY_PRICE, SERVICE_PRICE);
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(input);

        assertEquals(0, BigDecimal.ZERO.compareTo(r.arbitrageFee()));
        assertEquals(0, new BigDecimal("80.00").compareTo(r.chargeFee()));
        assertEquals(0, new BigDecimal("60.00").compareTo(r.serviceFee()));
        assertEquals(0, new BigDecimal("140.00").compareTo(r.total()));
    }

    @Test
    @DisplayName("仅充电桩遥测：无 PCS 电量时套利为 0，充电收入照常（缺失回退 0）")
    void should_onlyChargeRevenue_when_pcsTelemetryMissing() {
        TelemetryRevenueInput input = new TelemetryRevenueInput(
                0, 0,
                new BigDecimal("0.30"), new BigDecimal("1.05"),
                50.0, ENERGY_PRICE, SERVICE_PRICE);
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(input);

        assertEquals(0, BigDecimal.ZERO.compareTo(r.arbitrageFee()));
        assertEquals(0, new BigDecimal("40.00").compareTo(r.chargeFee()));
        assertEquals(0, new BigDecimal("30.00").compareTo(r.serviceFee()));
        assertEquals(0, new BigDecimal("70.00").compareTo(r.total()));
    }

    @Test
    @DisplayName("无 evcs_pricing 配置行：单价按 0 传入，充电收入为 0（宁可少计）")
    void should_zeroChargeRevenue_when_pricingMissing() {
        TelemetryRevenueInput input = new TelemetryRevenueInput(
                0, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                315.0, BigDecimal.ZERO, BigDecimal.ZERO);
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(input);

        assertEquals(0, BigDecimal.ZERO.compareTo(r.chargeFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.serviceFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.total()));
    }

    @Test
    @DisplayName("充电单价来自 evcs_pricing 行级配置：按传入价计费而非写死 0.80/0.60")
    void should_useRowLevelPricing_when_provided() {
        TelemetryRevenueInput input = new TelemetryRevenueInput(
                0, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                100.0, new BigDecimal("1.2000"), new BigDecimal("0.4000"));
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(input);

        assertEquals(0, new BigDecimal("120.00").compareTo(r.chargeFee()));
        assertEquals(0, new BigDecimal("40.00").compareTo(r.serviceFee()));
        assertEquals(0, new BigDecimal("160.00").compareTo(r.total()));
    }

    @Test
    @DisplayName("需量节省：削峰量 × 需量单价（削峰 50kW × 38 元/kW = 1900 元）")
    void should_calculateDemandSave_when_peakShavingProvided() {
        TelemetryRevenueInput input = new TelemetryRevenueInput(
                0, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                0, BigDecimal.ZERO, BigDecimal.ZERO,
                50.0, new BigDecimal("38.00"));
        TelemetryRevenueCalculator.RevenueBreakdown r = calc.calculate(input);

        assertEquals(0, new BigDecimal("1900.00").compareTo(r.demandSaveFee()));
        assertEquals(0, new BigDecimal("1900.00").compareTo(r.total()));
    }

    @Test
    @DisplayName("需量节省：无削峰量或无需求价时按 0（宁可少计）")
    void should_zeroDemandSave_when_inputMissing() {
        TelemetryRevenueCalculator.RevenueBreakdown noShaving = calc.calculate(new TelemetryRevenueInput(
                0, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                0, new BigDecimal("38.00")));
        TelemetryRevenueCalculator.RevenueBreakdown noPrice = calc.calculate(new TelemetryRevenueInput(
                0, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                50.0, BigDecimal.ZERO));

        assertEquals(0, BigDecimal.ZERO.compareTo(noShaving.demandSaveFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(noPrice.demandSaveFee()));
    }
}
