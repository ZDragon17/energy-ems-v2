package com.energy.revenue.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 充电收入拆分计算器（纯 POJO，无 Spring / DB 依赖）。
 *
 * <p>把一笔充电订单的收入拆成电费和服务费两部分，合计 = 电费 + 服务费。
 * 结果对象见 {@link ChargeRevenueResult}。</p>
 */
public class ChargeRevenueCalculator {

    /**
     * 计算充电收入拆分。
     *
     * @param kwh          充电量（kWh）
     * @param energyPrice  电费单价（元/kWh）
     * @param servicePrice  服务费单价（元/kWh）
     * @return 电费 / 服务费 / 合计
     */
    public ChargeRevenueResult calculate(double kwh, BigDecimal energyPrice, BigDecimal servicePrice) {
        BigDecimal energy = energyPrice.multiply(BigDecimal.valueOf(kwh))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal service = servicePrice.multiply(BigDecimal.valueOf(kwh))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = energy.add(service).setScale(2, RoundingMode.HALF_UP);
        return new ChargeRevenueResult(energy, service, total);
    }
}
