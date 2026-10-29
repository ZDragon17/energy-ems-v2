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
 *   <li>需量节省 = 0：遥测无「基线需量」口径，按 0 计防虚报（与 V4 演示回填口径一致），
 *       待基线口径（合同需量 / 上月最大需量等）经业务签字后接入；</li>
 *   <li>充电收入 = 电量 × 电费单价 / 服务费单价（{@link ChargeRevenueCalculator}）。</li>
 * </ul>
 */
public class TelemetryRevenueCalculator {

    /** 充电电费单价（元/kWh），暂用演示费率，待充电订单/定价配置接入（口径待业务签字） */
    static final BigDecimal CHARGE_ENERGY_PRICE = new BigDecimal("0.80");
    /** 充电服务费单价（元/kWh），暂用演示费率，待充电订单/定价配置接入（口径待业务签字） */
    static final BigDecimal CHARGE_SERVICE_PRICE = new BigDecimal("0.60");

    private final ArbitrageCalculator arbitrageCalc = new ArbitrageCalculator();
    private final ChargeRevenueCalculator chargeCalc = new ChargeRevenueCalculator();

    /**
     * 计算日收益各分项。
     *
     * @param input 遥测输入
     * @return 各分项金额（元）
     */
    public RevenueBreakdown calculate(TelemetryRevenueInput input) {
        BigDecimal arbitrage = arbitrageCalc.calculate(
                input.valleyChargeKwh(), input.valleyPrice(),
                input.peakDischargeKwh(), input.peakPrice());
        // 需量节省：无基线口径按 0（宁可少计不可多计）
        BigDecimal demandSave = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        ChargeRevenueResult charge = chargeCalc.calculate(
                input.chargeKwh(), CHARGE_ENERGY_PRICE, CHARGE_SERVICE_PRICE);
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
