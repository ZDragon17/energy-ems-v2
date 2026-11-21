package com.energy.billing.service;

import java.math.BigDecimal;

/**
 * 日粒度分时电费计算结果（{@link ITariffComputeService#compute} 的返回值）。
 *
 * @param peakKwh     峰段电量 kWh
 * @param flatKwh      平段电量 kWh
 * @param valleyKwh   谷段电量 kWh
 * @param energyFee    电度电费合计
 * @param maxDemandKw 当日最大需量 kW
 * @param demandPricePerKw 需量电价 元/kW（读 tariff_demand，无配置时回退默认 38）
 */
public record TouComputeResult(double peakKwh,
                               double flatKwh,
                               double valleyKwh,
                               BigDecimal energyFee,
                               double maxDemandKw,
                               BigDecimal demandPricePerKw,
                               String meterScope) {

    public TouComputeResult(double peakKwh, double flatKwh, double valleyKwh,
                            BigDecimal energyFee, double maxDemandKw, BigDecimal demandPricePerKw) {
        this(peakKwh, flatKwh, valleyKwh, energyFee, maxDemandKw, demandPricePerKw, null);
    }

    /** 需量电价兜底值（tariff_demand 无记录时使用，与原硬编码一致） */
    public static final BigDecimal DEFAULT_DEMAND_PRICE = new BigDecimal("38");
}
