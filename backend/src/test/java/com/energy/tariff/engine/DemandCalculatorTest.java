package com.energy.tariff.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link DemandCalculator} 边界测试。
 *
 * <p>覆盖：正常需量电费 = maxDemandKw × pricePerKw；maxDemandKw=0 / 负数 → 0。</p>
 */
class DemandCalculatorTest {

    private final DemandCalculator calc = new DemandCalculator();

    @Test
    @DisplayName("80 kW × 38 元/kW = 3040.00")
    void should_correctFee_when_normalDemand() {
        BigDecimal fee = calc.calculate(new BigDecimal("80"), new BigDecimal("38"));
        assertEquals(0, new BigDecimal("3040.00").compareTo(fee));
    }

    @Test
    @DisplayName("maxDemandKw=0 → 0")
    void should_zero_when_demandZero() {
        BigDecimal fee = calc.calculate(BigDecimal.ZERO, new BigDecimal("38"));
        assertEquals(0, BigDecimal.ZERO.compareTo(fee));
    }

    @Test
    @DisplayName("maxDemandKw 为负 → 0")
    void should_zero_when_demandNegative() {
        BigDecimal fee = calc.calculate(new BigDecimal("-5"), new BigDecimal("38"));
        assertEquals(0, BigDecimal.ZERO.compareTo(fee));
    }

    @Test
    @DisplayName("pricePerKw=0 → 0")
    void should_zero_when_priceZero() {
        BigDecimal fee = calc.calculate(new BigDecimal("80"), BigDecimal.ZERO);
        assertEquals(0, BigDecimal.ZERO.compareTo(fee));
    }
}
