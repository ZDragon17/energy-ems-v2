package com.energy.revenue.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 峰谷套利净收益计算器（纯 POJO，无 Spring / DB 依赖）。
 *
 * <p>典型场景：储能电池在谷段充电、峰段放电，赚取峰谷价差。
 * 净收益 = 放电收入 - 充电成本；若价差倒挂（放电收入 &lt; 充电成本），
 * 按业务约定收益取 max(0, ...)，即不亏钱也不记账亏损。</p>
 */
public class ArbitrageCalculator {

    /**
     * 计算单次充放循环的套利净收益。
     *
     * @param chargeKwh 谷段充电量（kWh）
     * @param valleyPrice 谷段充电单价（元/kWh）
     * @param dischargeKwh 峰段放电量（kWh）
     * @param peakPrice 峰段放电单价（元/kWh）
     * @return 套利净收益（元），保留 2 位小数；为负时返回 0
     */
    public BigDecimal calculate(double chargeKwh, BigDecimal valleyPrice,
                                double dischargeKwh, BigDecimal peakPrice) {
        BigDecimal chargeCost = valleyPrice.multiply(BigDecimal.valueOf(chargeKwh));
        BigDecimal dischargeIncome = peakPrice.multiply(BigDecimal.valueOf(dischargeKwh));
        BigDecimal net = dischargeIncome.subtract(chargeCost);
        if (net.signum() < 0) {
            net = BigDecimal.ZERO;
        }
        return net.setScale(2, RoundingMode.HALF_UP);
    }
}
