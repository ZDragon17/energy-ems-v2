package com.energy.revenue.calc;

import java.math.BigDecimal;

/**
 * 收益计算的遥测真实输入（值对象，无 Spring 依赖）。
 *
 * <p>全部来自 device_telemetry / tariff / evcs_pricing 表聚合，无任何硬编码 mock。
 * 遥测缺失项由装配器回退为 0 / 空集并打 log.warn（宁可少计不可多计）。</p>
 *
 * <p>指标口径（待业务签字确认）：：</p>
 * <ul>
 *   <li>PCS 套利电量：chargeKwh / dischargeKwh 逐拍增量，按站点求和；</li>
 *   <li>充电量：充电桩 chargingPower 逐小时平均功率 × 1h（时间加权近似，
 *       30s 采样率下 SUM×1h 会放大 120 倍，已修正）；</li>
 *   <li>充电单价：evcs_pricing 站点启用行（无配置行按 0 计，宁可少计）；</li>
 *   <li>需量节省：储能削峰抵减的需量电费 =（基线最大需量 − 实际最大需量）× 需量单价；
 *       基线需量 = 实际需量 + 储能净出力贡献（放电抬高基线、充电压低基线），
 *       需量按 15 分钟窗口平均的最大值取（与月需量计费同口径）。
 *       无需量价或无电表时按 0 计（宁可少计不可多计）。</li>
 * </ul>
 *
 * @param valleyChargeKwh    谷段充电量（kWh）
 * @param peakDischargeKwh   峰段放电量（kWh）
 * @param valleyPrice        谷段电价（元/kWh，tariff 方案谷段价）
 * @param peakPrice          峰段电价（元/kWh，tariff 方案峰段价）
 * @param chargeKwh          充电桩日充电量（kWh）
 * @param chargeEnergyPrice  充电电费单价（元/kWh，evcs_pricing；无配置=0）
 * @param chargeServicePrice 充电服务费单价（元/kWh，evcs_pricing；无配置=0）
 * @param demandSaveKw       需量节省量（kW，即基线需量与实际需量之差；无口径=0；
 *                           名从 kW 实义，勿当 kWh 复用——复审 B-8 命名修正）
 * @param demandPricePerKw   需量单价（元/kW；无配置=0）
 */
public record TelemetryRevenueInput(
        double valleyChargeKwh,
        double peakDischargeKwh,
        BigDecimal valleyPrice,
        BigDecimal peakPrice,
        double chargeKwh,
        BigDecimal chargeEnergyPrice,
        BigDecimal chargeServicePrice,
        double demandSaveKw,
        BigDecimal demandPricePerKw) {

    /**
     * 兼容构造（无需量口径）：需量节省按 0。
     *
     * @param valleyChargeKwh   谷段充电量
     * @param peakDischargeKwh  峰段放电量
     * @param valleyPrice       谷段电价
     * @param peakPrice         峰段电价
     * @param chargeKwh         充电量
     * @param chargeEnergyPrice 充电电费单价
     * @param chargeServicePrice 充电服务费单价
     */
    public TelemetryRevenueInput(double valleyChargeKwh, double peakDischargeKwh,
                                  BigDecimal valleyPrice, BigDecimal peakPrice,
                                  double chargeKwh, BigDecimal chargeEnergyPrice,
                                  BigDecimal chargeServicePrice) {
        this(valleyChargeKwh, peakDischargeKwh, valleyPrice, peakPrice, chargeKwh,
                chargeEnergyPrice, chargeServicePrice, 0, BigDecimal.ZERO);
    }

    /** 无遥测 / 无方案 / 无充电定价时的全零输入（收益按 0 计）。 */
    public static TelemetryRevenueInput empty() {
        return new TelemetryRevenueInput(0, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO);
    }
}
