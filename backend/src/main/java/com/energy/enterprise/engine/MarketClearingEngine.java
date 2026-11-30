package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 电力市场清算引擎。
 *
 * <p>三段口径：基线（simple_average / high_x_of_x）→ 偏差（实测对基线）→
 * 考核（死区 + 惩罚系数）；容量市场按义务容量与单价独立结算。</p>
 *
 * <p>算法版本随口径变化递增，历史清算结果保留 algorithm_version 以便追溯，不做静默改写。</p>
 */
public final class MarketClearingEngine {

    public static final String ALGORITHM_VERSION = "market-clearing-v1";

    /** 基线口径：合格样本算术平均 */
    public static final String BASELINE_SIMPLE_AVERAGE = "simple_average";
    /** 基线口径：合格样本中最高的 X 个取平均 */
    public static final String BASELINE_HIGH_X_OF_X = "high_x_of_x";

    private MarketClearingEngine() {
    }

    /** 清算入参。 */
    public record ClearingInput(
            String baselineMethod,
            List<BigDecimal> baselineSamples,
            Integer highX,
            BigDecimal scheduledKwh,
            BigDecimal measuredKwh,
            BigDecimal deadbandKwh,
            BigDecimal penaltyCoefficient,
            BigDecimal capacityObligationKw,
            BigDecimal capacityPricePerKw) {
    }

    /** 清算结果。 */
    public record ClearingResult(
            BigDecimal baselineKwh,
            BigDecimal deviationKwh,
            BigDecimal deviationRate,
            BigDecimal assessmentKwh,
            BigDecimal penaltyAmount,
            BigDecimal capacityPayment,
            String algorithmVersion) {
    }

    /** 执行清算。 */
    public static ClearingResult clear(ClearingInput input) {
        if (input == null) {
            throw new BusinessException("清算入参不能为空");
        }
        BigDecimal baseline = computeBaseline(input);
        BigDecimal scheduled = zeroIfNull(input.scheduledKwh());
        BigDecimal measured = zeroIfNull(input.measuredKwh());
        BigDecimal deadband = zeroIfNull(input.deadbandKwh());
        BigDecimal coefficient = zeroIfNull(input.penaltyCoefficient());

        BigDecimal deviation = measured.subtract(scheduled);
        BigDecimal deviationRate = baseline.signum() == 0
                ? BigDecimal.ZERO
                : deviation.divide(baseline, 6, RoundingMode.HALF_UP);
        BigDecimal absoluteDeviation = deviation.abs();
        BigDecimal assessment = absoluteDeviation.compareTo(deadband) > 0
                ? absoluteDeviation.subtract(deadband)
                : BigDecimal.ZERO;
        BigDecimal penalty = assessment.multiply(coefficient).setScale(4, RoundingMode.HALF_UP);
        BigDecimal capacityPayment = capacityPayment(input.capacityObligationKw(), input.capacityPricePerKw());

        return new ClearingResult(
                baseline.setScale(4, RoundingMode.HALF_UP),
                deviation.setScale(4, RoundingMode.HALF_UP),
                deviationRate,
                assessment.setScale(4, RoundingMode.HALF_UP),
                penalty,
                capacityPayment,
                ALGORITHM_VERSION);
    }

    /** 计算基线电量。 */
    public static BigDecimal computeBaseline(ClearingInput input) {
        List<BigDecimal> samples = input.baselineSamples();
        if (samples == null || samples.isEmpty()) {
            throw new BusinessException("基线样本为空，无法计算基线");
        }
        List<BigDecimal> qualified = samples.stream()
                .filter(sample -> sample != null && sample.signum() >= 0)
                .sorted((left, right) -> right.compareTo(left))
                .toList();
        if (qualified.isEmpty()) {
            throw new BusinessException("基线样本全部无效");
        }
        if (BASELINE_HIGH_X_OF_X.equals(input.baselineMethod())) {
            int highX = input.highX() == null ? 0 : input.highX();
            if (highX <= 0 || highX > qualified.size()) {
                throw new BusinessException("high_x_of_x 的 X 必须在 1.." + qualified.size() + " 之间");
            }
            BigDecimal sum = qualified.subList(0, highX).stream()
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            return sum.divide(BigDecimal.valueOf(highX), 6, RoundingMode.HALF_UP);
        }
        if (!BASELINE_SIMPLE_AVERAGE.equals(input.baselineMethod())) {
            throw new BusinessException("未知基线口径: " + input.baselineMethod());
        }
        BigDecimal sum = qualified.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(qualified.size()), 6, RoundingMode.HALF_UP);
    }

    /** 偏差率（以基线为分母）。 */
    public static BigDecimal deviationRate(BigDecimal baselineKwh, BigDecimal deviationKwh) {
        BigDecimal baseline = zeroIfNull(baselineKwh);
        if (baseline.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return zeroIfNull(deviationKwh).divide(baseline, 6, RoundingMode.HALF_UP);
    }

    /** 容量市场义务结算（容量补偿单价按 元/kW 计）。 */
    public static BigDecimal capacityPayment(BigDecimal obligationKw, BigDecimal pricePerKw) {
        return zeroIfNull(obligationKw).multiply(zeroIfNull(pricePerKw))
                .setScale(4, RoundingMode.HALF_UP);
    }

    private static BigDecimal zeroIfNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
