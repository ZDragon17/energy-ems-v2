package com.energy.revenue.calc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link DemandSavingCalculator} 单元测试。
 *
 * <p>覆盖：典型节电 80kW*38=3040、实际&gt;基线返回 0、基线=实际=0。</p>
 */
class DemandSavingCalculatorTest {

    private final DemandSavingCalculator calc = new DemandSavingCalculator();

    @Test
    @DisplayName("典型值：800-720=80kW * 38 元/kW = 3040")
    void should_return3040_when_baseline800Actual720() {
        BigDecimal saving = calc.calculate(800.0, 720.0, new BigDecimal("38"));
        assertEquals(0, new BigDecimal("3040.00").compareTo(saving));
    }

    @Test
    @DisplayName("实际&gt;基线：节省=0（不负收益）")
    void should_returnZero_when_actualGreaterThanBaseline() {
        BigDecimal saving = calc.calculate(700.0, 800.0, new BigDecimal("38"));
        assertEquals(0, BigDecimal.ZERO.compareTo(saving));
    }

    @Test
    @DisplayName("基线=实际：节省=0")
    void should_returnZero_when_baselineEqualsActual() {
        BigDecimal saving = calc.calculate(800.0, 800.0, new BigDecimal("38"));
        assertEquals(0, BigDecimal.ZERO.compareTo(saving));
    }

    @Test
    @DisplayName("基线=实际=0：节省=0")
    void should_returnZero_when_baselineAndActualZero() {
        BigDecimal saving = calc.calculate(0.0, 0.0, new BigDecimal("38"));
        assertEquals(0, BigDecimal.ZERO.compareTo(saving));
    }
}
