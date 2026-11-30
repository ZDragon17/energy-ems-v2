package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * 外部系统同步引擎：调度策略、失败分级、指数退避与回调验签。
 *
 * <p>回调验签用 HMAC-SHA256（密钥来自租户配置），并校验时间戳落在允许窗口内，
 * 防止重放。验签失败不抛异常而是返回不通过，由调用方决定拒绝或记警。</p>
 */
public final class IntegrationSyncEngine {

    public static final String ALGORITHM_VERSION = "integration-sync-v1";

    /** 回调验签允许的时间偏差窗口（秒） */
    public static final long CALLBACK_WINDOW_SECONDS = 300L;

    private IntegrationSyncEngine() {
    }

    /** 失败分级。 */
    public enum FailureKind {
        /** 可重试：网络抖动、超时、5xx */
        RETRYABLE,
        /** 不可重试：参数非法、鉴权失败、4xx */
        PERMANENT
    }

    /** 调度结果。 */
    public record ScheduleResult(Instant nextRunAt, long backoffSeconds, String reason) {
    }

    /** 验签结果。 */
    public record CallbackVerification(boolean valid, String reason) {
    }

    /**
     * 计算下一次执行时间：intervalSeconds 大于 0 走固定间隔，否则按退避计算。
     */
    public static ScheduleResult schedule(long intervalSeconds, int attempts,
                                          Instant lastRunAt, Instant now) {
        if (intervalSeconds > 0) {
            Instant base = lastRunAt == null ? now : lastRunAt;
            return new ScheduleResult(base.plusSeconds(intervalSeconds), intervalSeconds,
                    "固定间隔调度");
        }
        long backoff = backoffSeconds(attempts);
        Instant base = lastRunAt == null ? now : lastRunAt;
        return new ScheduleResult(base.plusSeconds(backoff), backoff, "指数退避调度");
    }

    /** 指数退避：2^attempts 秒，上限 1 小时。 */
    public static long backoffSeconds(int attempts) {
        if (attempts <= 0) {
            return 0L;
        }
        int exponent = Math.min(attempts, 16);
        long seconds = 1L << exponent;
        return Math.min(seconds, 3600L);
    }

    /** 失败分级：HTTP 5xx 与网络类错误可重试，4xx 与鉴权失败不可重试。 */
    public static FailureKind classifyFailure(int httpStatus, boolean networkError) {
        if (networkError) {
            return FailureKind.RETRYABLE;
        }
        if (httpStatus >= 500) {
            return FailureKind.RETRYABLE;
        }
        return FailureKind.PERMANENT;
    }

    /** 请求体摘要（用于幂等比对与留痕）。 */
    public static String digest(String payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = payload == null ? new byte[0] : payload.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new BusinessException("SHA-256 不可用");
        }
    }

    /**
     * 回调验签：HMAC-SHA256(secret, timestamp + "." + payload) 与签名比对，
     * 并校验时间戳落在允许窗口内以防重放。
     */
    public static CallbackVerification verifyCallback(String secret, long timestamp,
                                                       String payload, String signature,
                                                       long now) {
        if (secret == null || secret.isBlank() || signature == null || signature.isBlank()) {
            return new CallbackVerification(false, "缺少密钥或签名");
        }
        long drift = Math.abs(now - timestamp);
        if (drift > CALLBACK_WINDOW_SECONDS) {
            return new CallbackVerification(false,
                    "回调时间戳超出允许窗口 " + CALLBACK_WINDOW_SECONDS + "s");
        }
        String expected = hmacSha256(secret, timestamp + "." + (payload == null ? "" : payload));
        if (!expected.equalsIgnoreCase(signature)) {
            return new CallbackVerification(false, "回调签名不匹配");
        }
        return new CallbackVerification(true, "回调验签通过");
    }

    /** 同步策略的默认重试上限。 */
    public static int maxAttempts(BigDecimal configured) {
        if (configured == null) {
            return 5;
        }
        return Math.max(1, Math.min(configured.intValue(), 20));
    }

    /** 回调验签窗口。 */
    public static Duration callbackWindow() {
        return Duration.ofSeconds(CALLBACK_WINDOW_SECONDS);
    }

    private static String hmacSha256(String secret, String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new BusinessException("回调验签失败: " + e.getMessage());
        }
    }
}
