package com.energy.revenue.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 需量节电收益计算器（纯 POJO，无 Spring / DB 依赖）。
 *
 * <p>基线需量与实际需量的差值，乘以需量电价（元/kW·月），即当月节省的需量电费。
 * 实际需量超过基线时无节省（不产生负收益）。</p>
 */
public class DemandSavingCalculator {

    /**
     * 计算需量节省电费。
     *
     * @param baselineKw 基线最大需量（kW）
     * @param actualKw    实际最大需量（kW）
     * @param pricePerKw  需量电价（元/kW）
     * @return 节省金额（元），保留 2 位小数；实际 &gt;= 基线时返回 0
     */
    public BigDecimal calculate(double baselineKw, double actualKw, BigDecimal pricePerKw) {
        double savedKw = baselineKw - actualKw;
        if (savedKw <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return pricePerKw.multiply(BigDecimal.valueOf(savedKw))
                .setScale(2, RoundingMode.HALF_UP);
    }
}
