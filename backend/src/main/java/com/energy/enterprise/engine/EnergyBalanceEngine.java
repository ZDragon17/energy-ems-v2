package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * 多能源平衡与热力换算引擎。
 *
 * <p>三项能力：饱和蒸汽焓值查表插值 + 压力体积修正、管网损耗与设备效率换算、
 * 能源平衡核对（输入侧与输出侧差额是否在容差内）。</p>
 *
 * <p>焓值表为工程近似表（温度 → 饱和蒸汽焓），插值线性逼近；
 * 压力体积修正按理想气体比近似，误差需在文档中如实标注，
 * 不作为结算依据，只用于能效分析与平衡核对。</p>
 */
public final class EnergyBalanceEngine {

    public static final String ALGORITHM_VERSION = "energy-balance-v1";

    /** 饱和蒸汽焓近似表：温度(℃) → 焓值(kJ/kg) */
    private static final double[][] STEAM_ENTHALPY = {
            {0, 2501}, {20, 2538}, {40, 2574}, {60, 2608}, {80, 2643},
            {100, 2676}, {120, 2703}, {140, 2729}, {160, 2753}, {180, 2777},
            {200, 2798}, {240, 2839}, {280, 2878}, {320, 2914}, {360, 2948}
    };

    /** 热水介质比热近似：h = 4.1868 * T kJ/kg */
    private static final BigDecimal HOT_WATER_SPECIFIC_HEAT = new BigDecimal("4.1868");

    private EnergyBalanceEngine() {
    }

    /** 焓值结果。 */
    public record EnthalpyResult(String medium, BigDecimal temperatureC,
                                 BigDecimal pressureMpa,
                                 BigDecimal enthalpyKjPerKg, String method) {
    }

    /** 平衡核对结果。 */
    public record BalanceResult(boolean balanced, BigDecimal inputEnergy,
                                BigDecimal outputEnergy, BigDecimal difference,
                                BigDecimal tolerance, String reason) {
    }

    /** 计算比焓。 */
    public static EnthalpyResult enthalpy(String medium, BigDecimal temperatureC,
                                           BigDecimal pressureMpa) {
        if (temperatureC == null) {
            throw new BusinessException("焓值计算缺少温度");
        }
        String mode = medium == null ? "steam" : medium.toLowerCase();
        return switch (mode) {
            case "steam" -> new EnthalpyResult("steam", temperatureC, pressureMpa,
                    saturatedSteamEnthalpy(temperatureC), "饱和蒸汽焓近似表线性插值");
            case "hot_water" -> new EnthalpyResult("hot_water", temperatureC, pressureMpa,
                    HOT_WATER_SPECIFIC_HEAT.multiply(temperatureC)
                            .setScale(4, RoundingMode.HALF_UP),
                    "定压比热近似");
            default -> throw new BusinessException("未知介质: " + medium);
        };
    }

    /** 饱和蒸汽焓近似（温度超表按端点外推）。 */
    public static BigDecimal saturatedSteamEnthalpy(BigDecimal temperatureC) {
        double temperature = temperatureC.doubleValue();
        int last = STEAM_ENTHALPY.length - 1;
        if (temperature < STEAM_ENTHALPY[0][0] || temperature > STEAM_ENTHALPY[last][0]) {
            // 表外不做平推外推：360℃ 以上真实焓值与端点相差 200 kJ/kg 以上，
            // 平推会给出看似合理却错误的热力结果。
            throw new BusinessException("温度超出饱和蒸汽焓值表范围 ("
                    + STEAM_ENTHALPY[0][0] + "℃ ~ " + STEAM_ENTHALPY[last][0] + "℃): "
                    + temperatureC);
        }
        for (int index = 0; index < last; index++) {
            double lowTemp = STEAM_ENTHALPY[index][0];
            double highTemp = STEAM_ENTHALPY[index + 1][0];
            if (temperature >= lowTemp && temperature <= highTemp) {
                double lowEnthalpy = STEAM_ENTHALPY[index][1];
                double highEnthalpy = STEAM_ENTHALPY[index + 1][1];
                double ratio = (temperature - lowTemp) / (highTemp - lowTemp);
                double value = lowEnthalpy + ratio * (highEnthalpy - lowEnthalpy);
                return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP);
            }
        }
        return BigDecimal.valueOf(STEAM_ENTHALPY[last][1]).setScale(4, RoundingMode.HALF_UP);
    }

    /** 压力体积修正：把实测体积折算到参考状态。 */
    public static BigDecimal pressureVolumeCorrection(BigDecimal volume,
            BigDecimal temperatureC, BigDecimal pressureMpa,
            BigDecimal referenceTemperatureC, BigDecimal referencePressureMpa) {
        if (volume == null || temperatureC == null || pressureMpa == null
                || referenceTemperatureC == null || referencePressureMpa == null) {
            throw new BusinessException("压力体积修正缺少参数");
        }
        if (pressureMpa.signum() <= 0 || referencePressureMpa.signum() <= 0) {
            throw new BusinessException("压力必须大于 0");
        }
        BigDecimal measured = volume
                .multiply(referencePressureMpa)
                .multiply(absoluteKelvin(referenceTemperatureC));
        BigDecimal reference = pressureMpa.multiply(absoluteKelvin(temperatureC));
        if (reference.signum() == 0) {
            throw new BusinessException("压力体积修正分母为 0");
        }
        return measured.divide(reference, 6, RoundingMode.HALF_UP);
    }

    /** 管网损耗后的输出能量。 */
    public static BigDecimal applyNetworkLoss(BigDecimal inputEnergy, BigDecimal lossPct) {
        if (inputEnergy == null) {
            throw new BusinessException("缺少输入能量");
        }
        BigDecimal loss = lossPct == null ? BigDecimal.ZERO : lossPct;
        if (loss.signum() < 0 || loss.compareTo(new BigDecimal("100")) > 0) {
            throw new BusinessException("管网损耗率必须在 0..100 之间");
        }
        BigDecimal factor = new BigDecimal("100").subtract(loss)
                .divide(new BigDecimal("100"), 6, RoundingMode.HALF_UP);
        return inputEnergy.multiply(factor).setScale(4, RoundingMode.HALF_UP);
    }

    /** 设备效率折算后的有效输出。 */
    public static BigDecimal applyEfficiency(BigDecimal inputEnergy, BigDecimal efficiency) {
        if (inputEnergy == null) {
            throw new BusinessException("缺少输入能量");
        }
        BigDecimal rate = efficiency == null ? BigDecimal.ONE : efficiency;
        if (rate.signum() < 0 || rate.compareTo(new BigDecimal("1")) > 0) {
            throw new BusinessException("设备效率必须在 0..1 之间");
        }
        return inputEnergy.multiply(rate).setScale(4, RoundingMode.HALF_UP);
    }

    /** 能源平衡核对。 */
    public static BalanceResult balance(Map<String, BigDecimal> inputs,
                                         Map<String, BigDecimal> outputs,
                                         BigDecimal tolerancePct) {
        BigDecimal inputTotal = sum(inputs);
        BigDecimal outputTotal = sum(outputs);
        BigDecimal tolerance = tolerancePct == null ? new BigDecimal("5") : tolerancePct;
        if (inputTotal.signum() == 0) {
            return new BalanceResult(false, inputTotal, outputTotal, outputTotal, tolerance,
                    "输入侧合计为 0，无法核对");
        }
        BigDecimal difference = outputTotal.subtract(inputTotal);
        BigDecimal differencePct = difference.abs()
                .multiply(new BigDecimal("100"))
                .divide(inputTotal.abs(), 4, RoundingMode.HALF_UP);
        boolean balanced = differencePct.compareTo(tolerance) <= 0;
        return new BalanceResult(balanced, inputTotal, outputTotal, difference, tolerance,
                balanced ? "差额 " + differencePct + "% 在容差 " + tolerance + "% 内"
                        : "差额 " + differencePct + "% 超过容差 " + tolerance + "%");
    }

    private static BigDecimal sum(Map<String, BigDecimal> values) {
        if (values == null) {
            return BigDecimal.ZERO;
        }
        return values.values().stream()
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(4, RoundingMode.HALF_UP);
    }

    private static BigDecimal absoluteKelvin(BigDecimal celsius) {
        return celsius.add(new BigDecimal("273.15"));
    }
}
