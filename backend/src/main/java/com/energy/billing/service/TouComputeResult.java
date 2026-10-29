package com.energy.billing.service;

import java.math.BigDecimal;

/**
 * 日粒度分时电费计算结果（由 device 模块实现 ITariffComputeService 时返回）。
 *
 * @param peakKwh     峰段电量 kWh
 * @param flatKwh      平段电量 kWh
 * @param valleyKwh   谷段电量 kWh
 * @param energyFee    电度电费合计
 * @param maxDemandKw 当日最大需量 kW
 */
public record TouComputeResult(double peakKwh,
                               double flatKwh,
                               double valleyKwh,
                               BigDecimal energyFee,
                               double maxDemandKw) {
}
