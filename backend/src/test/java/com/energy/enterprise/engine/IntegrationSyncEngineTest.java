package com.energy.enterprise.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 外部系统同步引擎单测。 */
class IntegrationSyncEngineTest {

    @Test
    @DisplayName("固定间隔与指数退避两种调度")
    void schedulingModes() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        IntegrationSyncEngine.ScheduleResult fixed =
                IntegrationSyncEngine.schedule(60, 0, now, now);
        assertEquals(60L, fixed.backoffSeconds());
        assertEquals(now.plusSeconds(60), fixed.nextRunAt());
        IntegrationSyncEngine.ScheduleResult backoff =
                IntegrationSyncEngine.schedule(0, 3, now, now);
        assertEquals(8L, backoff.backoffSeconds());
    }

    @Test
    @DisplayName("退避封顶 1 小时")
    void backoffCapped() {
        assertEquals(3600L, IntegrationSyncEngine.backoffSeconds(20));
        assertEquals(0L, IntegrationSyncEngine.backoffSeconds(0));
    }

    @Test
    @DisplayName("失败分级区分可重试与不可重试")
    void failureClassification() {
        assertEquals(IntegrationSyncEngine.FailureKind.RETRYABLE,
                IntegrationSyncEngine.classifyFailure(503, false));
        assertEquals(IntegrationSyncEngine.FailureKind.RETRYABLE,
                IntegrationSyncEngine.classifyFailure(0, true));
        assertEquals(IntegrationSyncEngine.FailureKind.PERMANENT,
                IntegrationSyncEngine.classifyFailure(400, false));
    }

    @Test
    @DisplayName("回调验签通过且拒绝超时与错签")
    void callbackVerification() {
        String secret = "top-secret";
        long timestamp = 1_700_000_000L;
        String payload = "{\"id\":1}";
        String signature = hmac(secret, timestamp + "." + payload);
        assertTrue(IntegrationSyncEngine.verifyCallback(
                secret, timestamp, payload, signature, timestamp).valid());
        assertFalse(IntegrationSyncEngine.verifyCallback(
                secret, timestamp - 3600, payload, signature, timestamp).valid());
        assertFalse(IntegrationSyncEngine.verifyCallback(
                secret, timestamp, payload, "deadbeef", timestamp).valid());
    }

    @Test
    @DisplayName("摘要稳定且重试上限受控")
    void digestAndMaxAttempts() {
        assertEquals(IntegrationSyncEngine.digest("abc"), IntegrationSyncEngine.digest("abc"));
        assertEquals(5, IntegrationSyncEngine.maxAttempts(null));
        assertEquals(1, IntegrationSyncEngine.maxAttempts(BigDecimal.ZERO));
        assertEquals(20, IntegrationSyncEngine.maxAttempts(new BigDecimal("100")));
    }

    private static String hmac(String secret, String content) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(
                    mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
