package com.energy.enterprise.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 数据质量引擎单测。 */
class DataQualityEngineTest {

    private static final List<BigDecimal> HISTORY = List.of(
            new BigDecimal("100"), new BigDecimal("102"), new BigDecimal("98"),
            new BigDecimal("101"), new BigDecimal("99"), new BigDecimal("100"));

    @Test
    @DisplayName("完整度按实际/期望计")
    void completenessRatio() {
        DataQualityEngine.Completeness result = DataQualityEngine.completeness(24, 18);
        assertEquals(0, new BigDecimal("75.0000").compareTo(result.percent()));
    }

    @Test
    @DisplayName("尖峰被判异常，平稳值不判")
    void anomalyDetection() {
        List<BigDecimal> spike = new java.util.ArrayList<>(HISTORY);
        spike.add(new BigDecimal("500"));
        assertTrue(DataQualityEngine.detectAnomaly(spike, null).detected());
        List<BigDecimal> calm = new java.util.ArrayList<>(HISTORY);
        calm.add(new BigDecimal("100"));
        assertFalse(DataQualityEngine.detectAnomaly(calm, null).detected());
    }

    @Test
    @DisplayName("样本不足不产出误报")
    void insufficientSamplesNoVerdict() {
        DataQualityEngine.AnomalyResult result = DataQualityEngine.detectAnomaly(
                List.of(new BigDecimal("1"), new BigDecimal("2")), null);
        assertFalse(result.detected());
    }

    @Test
    @DisplayName("满 5 条样本即可判定，不多要一条")
    void fiveSamplesAreEnough() {
        List<BigDecimal> history = new java.util.ArrayList<>(HISTORY);
        history.add(new BigDecimal("500"));
        assertTrue(DataQualityEngine.detectAnomaly(history, null).detected());
    }

    @Test
    @DisplayName("漂移按相对偏移率判定")
    void driftDetection() {
        DataQualityEngine.DriftResult drifted = DataQualityEngine.detectDrift(
                new BigDecimal("100"), new BigDecimal("105"), new BigDecimal("2"));
        assertTrue(drifted.drifted());
        assertEquals(0, new BigDecimal("5.0000").compareTo(drifted.driftPct()));
        DataQualityEngine.DriftResult stable = DataQualityEngine.detectDrift(
                new BigDecimal("100"), new BigDecimal("101"), new BigDecimal("2"));
        assertFalse(stable.drifted());
    }

    @Test
    @DisplayName("插值策略行为符合预期")
    void interpolationStrategies() {
        DataQualityEngine.InterpolationResult linear = DataQualityEngine.interpolate(
                "linear", new BigDecimal("10"), new BigDecimal("20"));
        assertTrue(linear.interpolated());
        assertEquals(0, new BigDecimal("15.0000").compareTo(linear.value()));
        DataQualityEngine.InterpolationResult hold = DataQualityEngine.interpolate(
                "hold", new BigDecimal("10"), null);
        assertTrue(hold.interpolated());
        assertEquals(0, new BigDecimal("10").compareTo(hold.value()));
        DataQualityEngine.InterpolationResult none = DataQualityEngine.interpolate(
                "none", new BigDecimal("10"), new BigDecimal("20"));
        assertFalse(none.interpolated());
    }
}
