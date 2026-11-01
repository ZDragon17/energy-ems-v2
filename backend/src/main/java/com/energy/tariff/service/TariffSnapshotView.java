package com.energy.tariff.service;

import com.energy.tariff.engine.StepPrice;
import com.energy.tariff.engine.TariffPeriod;

import java.math.BigDecimal;
import java.util.List;

/**
 * 快照费率视图（值对象）：计算引擎消费的费率数据载体，
 * 与 tariff_scheme 活表解耦——数据源可以是快照 JSON 反序列化，也可以是活表装配。
 *
 * @param mode              计费模式：tou / stepped / demand
 * @param periods           TOU 时段表（tou 模式）
 * @param steps             阶梯表（stepped 模式）
 * @param demandPricePerKw  需量电价（元/kW，快照未含则为 null）
 */
public record TariffSnapshotView(String mode, List<TariffPeriod> periods,
                                 List<StepPrice> steps, BigDecimal demandPricePerKw) {
}
