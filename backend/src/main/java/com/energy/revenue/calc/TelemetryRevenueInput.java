package com.energy.revenue.calc;

import java.math.BigDecimal;

/**
 * 收益计算的遥测真实输入（值对象，无 Spring 依赖）。
 *
 * <p>全部来自 device_telemetry / tariff 表聚合，无任何硬编码 mock。
 * 遥测缺失项由装配器回退为 0 / 空集并打 log.warn（宁可少计不可多计）。</p>
 *
 * <p>指标口径（待业务签字确认，与 V4 演示种子 g3-seed 对齐）：</p>
 * <ul>
 *   <li>PCS 套利电量：chargeKwh / dischargeKwh 逐小时增量，按站点求和；</li>
 *   <li>充电量：充电桩 chargingPower 小时功率求和（kW×1h≈kWh）；</li>
 *   <li>需量基线：遥测无基线口径，需量节省按 0（防虚报，与 V4 回填口径一致）。</li>
 * </ul>
 *
 * @param valleyChargeKwh   谷段充电量（kWh）
 * @param peakDischargeKwh  峰段放电量（kWh）
 * @param valleyPrice       谷段电价（元/kWh，tariff 方案谷段价）
 * @param peakPrice         峰段电价（元/kWh，tariff 方案峰段价）
 * @param chargeKwh         充电桩日充电量（kWh）
 */
public record TelemetryRevenueInput(
        double valleyChargeKwh,
        double peakDischargeKwh,
        BigDecimal valleyPrice,
        BigDecimal peakPrice,
        double chargeKwh) {

    /** 无遥测 / 无方案时的全零输入（收益按 0 计）。 */
    public static TelemetryRevenueInput empty() {
        return new TelemetryRevenueInput(0, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0);
    }
}
