package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

/**
 * AI 平台化引擎：特征版本、训练状态机、实验分流与模型漂移。
 *
 * <p>实验分流用主体的确定性哈希取桶，保证同一主体在实验期内始终落在同一
 * 分组（不依赖随机数，避免重启后分组漂移导致指标不可比）。</p>
 */
public final class AiPlatformEngine {

    public static final String ALGORITHM_VERSION = "ai-platform-v1";

    private static final List<String> TRAINING_STATES =
            List.of("queued", "running", "succeeded", "failed");

    private AiPlatformEngine() {
    }

    /** 训练状态转移结果。 */
    public record TrainingTransition(String from, String to, boolean allowed, String reason) {
    }

    /** 实验分流结果。 */
    public record Assignment(String variant, int bucket, int bucketCount) {
    }

    /** 漂移检测结果。 */
    public record DriftMonitorResult(BigDecimal psi, boolean drifted, String reason) {
    }

    /** 训练任务状态转移。 */
    public static TrainingTransition transition(String current, String event) {
        String from = current == null ? "queued" : current;
        String to = event == null ? "" : event.toLowerCase();
        if (!TRAINING_STATES.contains(to)) {
            throw new BusinessException("未知训练状态: " + event);
        }
        boolean allowed = switch (from) {
            case "queued" -> "running".equals(to) || "failed".equals(to);
            case "running" -> "succeeded".equals(to) || "failed".equals(to);
            default -> false;
        };
        return new TrainingTransition(from, to, allowed,
                allowed ? "状态转移合法" : "非法状态转移: " + from + " → " + to);
    }

    /** 特征集版本递增（v1 / v2 ...）。 */
    public static String nextFeatureVersion(String current) {
        if (current == null || current.isBlank()) {
            return "v1";
        }
        String trimmed = current.trim();
        if (trimmed.length() < 2 || trimmed.charAt(0) != 'v') {
            throw new BusinessException("特征版本号格式非法（应为 v1 / v2 ...）: " + current);
        }
        String digits = trimmed.substring(1);
        for (int index = 0; index < digits.length(); index++) {
            if (!Character.isDigit(digits.charAt(index))) {
                throw new BusinessException("特征版本号格式非法（应为 v1 / v2 ...）: " + current);
            }
        }
        int version = Integer.parseInt(digits);
        return "v" + (version + 1);
    }

    /**
     * 实验分流：按主体哈希取桶。
     *
     * @param subjectId 主体标识（设备/站点/用户）
     * @param variants 变体列表
     * @param bucketCount 桶数（默认 1000）
     */
    public static Assignment assign(String subjectId, List<String> variants, int bucketCount) {
        if (subjectId == null || subjectId.isBlank()) {
            throw new BusinessException("实验分流缺少主体标识");
        }
        if (variants == null || variants.isEmpty()) {
            throw new BusinessException("实验分流缺少变体");
        }
        int buckets = bucketCount <= 0 ? 1000 : bucketCount;
        int bucket = Math.floorMod(hash(subjectId), buckets);
        int index = (int) Math.floorMod((long) bucket * variants.size(), variants.size());
        return new Assignment(variants.get(index), bucket, buckets);
    }

    /**
     * 模型漂移：期望分布与实际分布的 PSI（population stability index）。
     *
     * @param expected 期望分布（分箱 → 占比）
     * @param actual 实际分布（分箱 → 占比）
     * @param threshold PSI 告警阈值，默认 0.2
     */
    public static DriftMonitorResult monitorDrift(Map<String, BigDecimal> expected,
                                                  Map<String, BigDecimal> actual,
                                                  BigDecimal threshold) {
        if (expected == null || expected.isEmpty() || actual == null || actual.isEmpty()) {
            throw new BusinessException("漂移检测缺少期望或实际分布");
        }
        BigDecimal limit = threshold == null ? new BigDecimal("0.2") : threshold;
        BigDecimal psi = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> entry : expected.entrySet()) {
            BigDecimal expectedRatio = entry.getValue();
            if (expectedRatio == null || expectedRatio.signum() <= 0) {
                continue;
            }
            BigDecimal actualRatio = actual.get(entry.getKey());
            BigDecimal actualValue = actualRatio == null ? BigDecimal.ZERO : actualRatio;
            if (actualValue.signum() <= 0) {
                actualValue = new BigDecimal("0.0001");
            }
            double ratio = expectedRatio.doubleValue() / actualValue.doubleValue();
            double contribution = Math.log(ratio) * actualValue.doubleValue();
            psi = psi.add(BigDecimal.valueOf(contribution));
        }
        BigDecimal result = psi.abs().setScale(6, RoundingMode.HALF_UP);
        boolean drifted = result.compareTo(limit) > 0;
        return new DriftMonitorResult(result, drifted,
                drifted ? "PSI " + result + " 超过阈值 " + limit
                        : "PSI " + result + " 在阈值 " + limit + " 内");
    }

    private static int hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            int result = 0;
            for (int index = 0; index < 4; index++) {
                result = (result << 8) | (bytes[index] & 0xFF);
            }
            return result;
        } catch (NoSuchAlgorithmException e) {
            throw new BusinessException("SHA-256 不可用");
        }
    }
}
