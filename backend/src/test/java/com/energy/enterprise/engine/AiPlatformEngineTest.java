package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AI 平台引擎单测。 */
class AiPlatformEngineTest {

    @Test
    @DisplayName("训练状态机只允许合法转移")
    void trainingTransitions() {
        assertTrue(AiPlatformEngine.transition("queued", "running").allowed());
        assertTrue(AiPlatformEngine.transition("running", "succeeded").allowed());
        assertFalse(AiPlatformEngine.transition("queued", "succeeded").allowed());
        assertFalse(AiPlatformEngine.transition("succeeded", "running").allowed());
        assertThrows(BusinessException.class,
                () -> AiPlatformEngine.transition("queued", "unknown"));
    }

    @Test
    @DisplayName("特征版本递增")
    void featureVersionIncrement() {
        assertEquals("v1", AiPlatformEngine.nextFeatureVersion(null));
        assertEquals("v2", AiPlatformEngine.nextFeatureVersion("v1"));
        assertEquals("v11", AiPlatformEngine.nextFeatureVersion("v10"));
        assertThrows(BusinessException.class,
                () -> AiPlatformEngine.nextFeatureVersion("1.0"));
    }

    @Test
    @DisplayName("实验分流对同一主体稳定")
    void experimentAssignmentIsStable() {
        List<String> variants = List.of("A", "B", "C");
        AiPlatformEngine.Assignment first =
                AiPlatformEngine.assign("device-1", variants, 1000);
        AiPlatformEngine.Assignment second =
                AiPlatformEngine.assign("device-1", variants, 1000);
        assertEquals(first.variant(), second.variant());
        assertEquals(first.bucket(), second.bucket());
        assertTrue(variants.contains(first.variant()));
    }

    @Test
    @DisplayName("PSI 漂移超阈值告警")
    void driftMonitoring() {
        Map<String, BigDecimal> expected = Map.of(
                "low", new BigDecimal("0.5"), "high", new BigDecimal("0.5"));
        Map<String, BigDecimal> same = Map.of(
                "low", new BigDecimal("0.5"), "high", new BigDecimal("0.5"));
        assertFalse(AiPlatformEngine.monitorDrift(expected, same, null).drifted());
        Map<String, BigDecimal> shifted = Map.of(
                "low", new BigDecimal("0.95"), "high", new BigDecimal("0.05"));
        assertTrue(AiPlatformEngine.monitorDrift(expected, shifted, null).drifted());
    }
}
