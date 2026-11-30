package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 市场清算引擎单测。 */
class MarketClearingEngineTest {

    private static final List<BigDecimal> SAMPLES = List.of(
            new BigDecimal("100"), new BigDecimal("120"), new BigDecimal("90"),
            new BigDecimal("110"), new BigDecimal("80"), new BigDecimal("95"));

    @Test
    @DisplayName("简单平均基线与偏差考核")
    void simpleAverageBaseline() {
        MarketClearingEngine.ClearingInput input = new MarketClearingEngine.ClearingInput(
                MarketClearingEngine.BASELINE_SIMPLE_AVERAGE, SAMPLES, null,
                new BigDecimal("100"), new BigDecimal("130"),
                new BigDecimal("20"), new BigDecimal("0.5"),
                null, null);
        MarketClearingEngine.ClearingResult result = MarketClearingEngine.clear(input);
        assertEquals(0, new BigDecimal("99.1667").compareTo(result.baselineKwh()));
        assertEquals(0, new BigDecimal("30").compareTo(result.deviationKwh()));
        assertEquals(0, new BigDecimal("10").compareTo(result.assessmentKwh()));
        assertEquals(0, new BigDecimal("5.0000").compareTo(result.penaltyAmount()));
    }

    @Test
    @DisplayName("偏差在死区内不考核")
    void deviationInsideDeadband() {
        MarketClearingEngine.ClearingInput input = new MarketClearingEngine.ClearingInput(
                MarketClearingEngine.BASELINE_SIMPLE_AVERAGE, SAMPLES, null,
                new BigDecimal("100"), new BigDecimal("110"),
                new BigDecimal("20"), new BigDecimal("0.5"),
                null, null);
        MarketClearingEngine.ClearingResult result = MarketClearingEngine.clear(input);
        assertEquals(0, BigDecimal.ZERO.compareTo(result.assessmentKwh()));
        assertEquals(0, BigDecimal.ZERO.compareTo(result.penaltyAmount()));
    }

    @Test
    @DisplayName("high_x_of_x 取最高 X 个均值")
    void highXOfXBaseline() {
        MarketClearingEngine.ClearingInput input = new MarketClearingEngine.ClearingInput(
                MarketClearingEngine.BASELINE_HIGH_X_OF_X, SAMPLES, 2,
                new BigDecimal("100"), new BigDecimal("100"),
                BigDecimal.ZERO, BigDecimal.ONE,
                null, null);
        MarketClearingEngine.ClearingResult result = MarketClearingEngine.clear(input);
        assertEquals(0, new BigDecimal("115.0000").compareTo(result.baselineKwh()));
    }

    @Test
    @DisplayName("容量市场义务结算与非法口径拒绝")
    void capacityAndInvalidInput() {
        BigDecimal payment = MarketClearingEngine.capacityPayment(
                new BigDecimal("100"), new BigDecimal("15"));
        assertEquals(0, new BigDecimal("1500.0000").compareTo(payment));
        assertThrows(BusinessException.class, () -> MarketClearingEngine.clear(
                new MarketClearingEngine.ClearingInput("unknown", SAMPLES, null,
                        null, null, null, null, null, null)));
        assertThrows(BusinessException.class, () -> MarketClearingEngine.clear(
                new MarketClearingEngine.ClearingInput(
                        MarketClearingEngine.BASELINE_HIGH_X_OF_X, SAMPLES, 99,
                        null, null, null, null, null, null)));
    }

    @Test
    @DisplayName("基线为 0 时偏差率为 0")
    void zeroBaselineDeviationRate() {
        BigDecimal rate = MarketClearingEngine.deviationRate(BigDecimal.ZERO, new BigDecimal("5"));
        assertEquals(0, BigDecimal.ZERO.compareTo(rate));
        BigDecimal normal = MarketClearingEngine.deviationRate(
                new BigDecimal("100"), new BigDecimal("10"));
        assertEquals(0, new BigDecimal("0.1").compareTo(normal));
    }
}
