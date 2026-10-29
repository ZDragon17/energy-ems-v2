package com.energy.revenue.calc;

import java.math.BigDecimal;

/**
 * 充电收入拆分结果（值对象）。
 *
 * @param energyFee   电费（元）
 * @param serviceFee  服务费（元）
 * @param totalFee    合计（元）
 */
public record ChargeRevenueResult(BigDecimal energyFee, BigDecimal serviceFee, BigDecimal totalFee) {
}
