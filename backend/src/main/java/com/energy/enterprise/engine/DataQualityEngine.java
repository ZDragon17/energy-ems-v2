package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据质量检测引擎。
 *
 * <p>四类能力：完整度统计、异常检测（MAD 稳健 Z 分数）、传感器漂移检测
 * （分段均值偏移 + 相对漂移率）、缺失插值策略。</p>
 *
 * <p>异常检测用中位数绝对偏差而非标准差，避免单点尖峰把阈值拉高；
 * 样本量不足时直接判定「不可判定」，不产出误报。</p>
 */
public final class DataQualityEngine {

    public static final String ALGORITHM_VERSION = "data-quality-v1";

    /** 判定样本量下限 */
    private static final int MIN_SAMPLES = 5;

    private DataQualityEngine() {
    }

    /** 完整度结果。 */
    public record Completeness(int expectedCount, int actualCount, BigDecimal percent) {
    }

    /** 异常检测结果。 */
    public record AnomalyResult(boolean detected, BigDecimal score, BigDecimal median,
                                BigDecimal mad, BigDecimal threshold, String reason) {
    }

    /** 漂移检测结果。 */
    public record DriftResult(boolean drifted, BigDecimal baselineMean, BigDecimal currentMean,
                              BigDecimal driftPct, String reason) {
    }

    /** 插值结果。 */
    public record InterpolationResult(boolean interpolated, BigDecimal value, String strategy,
                                      String reason) {
    }

    /** 统计完整度。 */
    public static Completeness completeness(int expectedCount, int actualCount) {
        if (expectedCount <= 0) {
            throw new BusinessException("期望样本数必须大于 0");
        }
        if (actualCount < 0 || actualCount > expectedCount) {
            throw new BusinessException("实际样本数非法");
        }
        BigDecimal percent = new BigDecimal(actualCount)
                .multiply(new BigDecimal("100"))
                .divide(new BigDecimal(expectedCount), 4, RoundingMode.HALF_UP);
        return new Completeness(expectedCount, actualCount, percent);
    }

    /**
     * 异常检测：以中位数绝对偏差为尺度计算稳健 Z 分数。
     *
     * @param history   历史样本（按时间升序，最后一个为待判定点）
     * @param threshold 稳健 Z 分数阈值，默认 3.5
     */
    public static AnomalyResult detectAnomaly(List<BigDecimal> history, BigDecimal threshold) {
        if (history == null || history.size() < MIN_SAMPLES + 1) {
            return new AnomalyResult(false, BigDecimal.ZERO, null, null, null,
                    "样本不足 " + MIN_SAMPLES + " 条，不做判定");
        }
        List<BigDecimal> window = new ArrayList<>(history.subList(0, history.size() - 1));
        BigDecimal median = median(window);
        List<BigDecimal> deviations = new ArrayList<>();
        for (BigDecimal sample : window) {
            deviations.add(sample.subtract(median).abs());
        }
        BigDecimal mad = median(deviations);
        BigDecimal limit = threshold == null ? new BigDecimal("3.5") : threshold;
        BigDecimal observed = history.get(history.size() - 1);
        if (mad.signum() == 0) {
            boolean detected = observed.subtract(median).abs().signum() != 0;
            return new AnomalyResult(detected, BigDecimal.ZERO, median, BigDecimal.ZERO, limit,
                    detected ? "样本无离散度，偏离中位数即判异常" : "样本无离散度且未偏离");
        }
        BigDecimal score = observed.subtract(median).abs()
                .divide(mad.multiply(new BigDecimal("1.4826")), 4, RoundingMode.HALF_UP);
        boolean detected = score.compareTo(limit) > 0;
        return new AnomalyResult(detected, score, median, mad, limit,
                detected ? "稳健 Z 分数 " + score + " 超过阈值 " + limit : "稳健 Z 分数在阈值内");
    }

    /**
     * 传感器漂移检测：比较基线段与当前段的均值偏移。
     *
     * @param baselineMean 基线段均值
     * @param currentMean  当前段均值
     * @param thresholdPct 允许的相对漂移百分比
     */
    public static DriftResult detectDrift(BigDecimal baselineMean, BigDecimal currentMean,
                                           BigDecimal thresholdPct) {
        if (baselineMean == null || currentMean == null) {
            throw new BusinessException("漂移检测缺少基线或当前均值");
        }
        BigDecimal limit = thresholdPct == null ? new BigDecimal("2") : thresholdPct;
        if (baselineMean.signum() == 0) {
            return new DriftResult(false, baselineMean, currentMean, BigDecimal.ZERO,
                    "基线均值为 0，不做漂移判定");
        }
        BigDecimal driftPct = currentMean.subtract(baselineMean)
                .multiply(new BigDecimal("100"))
                .divide(baselineMean.abs(), 4, RoundingMode.HALF_UP);
        boolean drifted = driftPct.abs().compareTo(limit) > 0;
        return new DriftResult(drifted, baselineMean, currentMean, driftPct,
                drifted ? "漂移率 " + driftPct + "% 超过阈值 " + limit + "%"
                        : "漂移率在阈值内");
    }

    /**
     * 缺失插值。
     *
     * @param strategy linear / hold / none
     * @param previous 前一个有效值
     * @param next     后一个有效值
     */
    public static InterpolationResult interpolate(String strategy, BigDecimal previous,
                                                  BigDecimal next) {
        String mode = strategy == null ? "none" : strategy.toLowerCase();
        return switch (mode) {
            case "linear" -> {
                if (previous == null || next == null) {
                    yield new InterpolationResult(false, null, "linear",
                            "linear 缺少前后值，无法插值");
                }
                yield new InterpolationResult(true,
                        previous.add(next).divide(new BigDecimal("2"), 4, RoundingMode.HALF_UP),
                        "linear", "线性插值完成");
            }
            case "hold" -> {
                if (previous == null) {
                    yield new InterpolationResult(false, null, "hold",
                            "hold 缺少前值，无法保持");
                }
                yield new InterpolationResult(true, previous, "hold", "保持前值");
            }
            case "none" -> new InterpolationResult(false, null, "none", "按 none 策略不插值");
            default -> throw new BusinessException("未知插值策略: " + strategy);
        };
    }

    private static BigDecimal median(List<BigDecimal> values) {
        if (values.isEmpty()) {
            throw new BusinessException("样本为空，无法计算中位数");
        }
        List<BigDecimal> sorted = new ArrayList<>(values);
        sorted.sort(BigDecimal::compareTo);
        int size = sorted.size();
        if (size % 2 == 1) {
            return sorted.get(size / 2);
        }
        return sorted.get(size / 2 - 1).add(sorted.get(size / 2))
                .divide(new BigDecimal("2"), 6, RoundingMode.HALF_UP);
    }
}
