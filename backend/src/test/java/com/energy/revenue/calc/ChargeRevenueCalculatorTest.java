package com.energy.revenue.calc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ChargeRevenueCalculator} 单元测试。
 *
 * <p>覆盖：电费/服务费/合计拆分、0 电量边界。</p>
 */
class ChargeRevenueCalculatorTest {

    private final ChargeRevenueCalculator calc = new ChargeRevenueCalculator();

    @Test
    @DisplayName("典型拆分：100kWh 电0.8 服0.2 -> 电费80 服务费20 合计100")
    void should_splitCorrectly_when_typicalKwh() {
        ChargeRevenueResult r = calc.calculate(100.0,
                new BigDecimal("0.80"), new BigDecimal("0.20"));
        assertEquals(0, new BigDecimal("80.00").compareTo(r.energyFee()));
        assertEquals(0, new BigDecimal("20.00").compareTo(r.serviceFee()));
        assertEquals(0, new BigDecimal("100.00").compareTo(r.totalFee()));
    }

    @Test
    @DisplayName("合计=电费+服务费")
    void should_totalEqualSum_when_addedUp() {
        ChargeRevenueResult r = calc.calculate(33.5,
                new BigDecimal("0.75"), new BigDecimal("0.15"));
        BigDecimal expectedTotal = r.energyFee().add(r.serviceFee());
        assertEquals(0, expectedTotal.compareTo(r.totalFee()));
    }

    @Test
    @DisplayName("0 电量：三项均为 0")
    void should_returnZero_when_kwhZero() {
        ChargeRevenueResult r = calc.calculate(0.0,
                new BigDecimal("0.80"), new BigDecimal("0.20"));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.energyFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.serviceFee()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.totalFee()));
    }
}
