package com.energy.revenue.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 遥测输入收益计算器（纯 POJO，无 Spring / DB 依赖）。
 *
 * <p>输入 {@link TelemetryRevenueInput}（由遥测装配器从 device_telemetry / tariff
 * 聚合而来），复用既有三个计算器出各分项金额。公式与原 mock 版本一致，仅输入源真实化
 * （口径待业务签字确认）：</p>
 * <ul>
 *   <li>套利 = 峰放收入 − 谷充成本，负价差按 0（{@link ArbitrageCalculator}）；</li>
 *   <li>需量节省 = 削峰量（kW）× 需量单价（元/kW）：削峰量由装配器按
 *       「基线最大需量 − 实际最大需量」算出（15 分钟窗口平均最大需量，与月需量同口径），
 *       无电表/无储能/无需求价时为 0（宁可少计不可多计）；</li>
 *   <li>充电收入 = 电量 × 电费单价 / 服务费单价（{@link ChargeRevenueCalculator}），
 *       单价由装配器从 evcs_pricing 站点启用行传入，无配置行按 0 计（宁可少计）。</li>
 * </ul>
 */
public class TelemetryRevenueCalculator {

    private final ArbitrageCalculator arbitrageCalc = new ArbitrageCalculator();
    private final ChargeRevenueCalculator chargeCalc = new ChargeRevenueCalculator();

    /**
     * 计算日收益各分项。
     *
     * @param input 遥测输入（含 evcs_pricing 充电单价，无配置为 0）
     * @return 各分项金额（元）
     */
    public RevenueBreakdown calculate(TelemetryRevenueInput input) {
        BigDecimal arbitrage = arbitrageCalc.calculate(
                input.valleyChargeKwh(), input.valleyPrice(),
                input.peakDischargeKwh(), input.peakPrice());
        // 需量节省：削峰量（kW）× 需量单价（元/kW）；无口径时两者为 0，结果为 0
        BigDecimal demandSave = input.demandSaveKwh() <= 0 || input.demandPricePerKw() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.valueOf(input.demandSaveKwh())
                        .multiply(input.demandPricePerKw())
                        .setScale(2, RoundingMode.HALF_UP);
        ChargeRevenueResult charge = chargeCalc.calculate(
                input.chargeKwh(), input.chargeEnergyPrice(), input.chargeServicePrice());
        return new RevenueBreakdown(arbitrage, demandSave, charge.energyFee(), charge.serviceFee());
    }

    /**
     * 日收益分项（值对象）。
     *
     * @param arbitrageFee 峰谷套利收益（元）
     * @param demandSaveFee 需量节省（元，当前恒 0）
     * @param chargeFee     充电电费（元）
     * @param serviceFee    服务费收入（元）
     */
    public record RevenueBreakdown(BigDecimal arbitrageFee, BigDecimal demandSaveFee,
                                   BigDecimal chargeFee, BigDecimal serviceFee) {

        /** 合计 = 套利 + 需量节省 + 电费 + 服务费（2 位小数）。 */
        public BigDecimal total() {
            return arbitrageFee.add(demandSaveFee).add(chargeFee).add(serviceFee)
                    .setScale(2, RoundingMode.HALF_UP);
        }
    }
}
