package com.energy.revenue.calc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ArbitrageCalculator} 单元测试。
 *
 * <p>覆盖：正价差收益、负价差（max(0) 兜底）、充放电量为 0。</p>
 */
class ArbitrageCalculatorTest {

    private final ArbitrageCalculator calc = new ArbitrageCalculator();

    @Test
    @DisplayName("正价差：放电收入-充电成本=净收益")
    void should_returnPositive_when_peakPriceGreaterThanValley() {
        // 谷充 100kWh @0.30 = 30；峰放 95kWh @1.05 = 99.75；净 = 69.75
        BigDecimal net = calc.calculate(100.0, new BigDecimal("0.30"),
                95.0, new BigDecimal("1.05"));
        assertEquals(0, new BigDecimal("69.75").compareTo(net));
    }

    @Test
    @DisplayName("负价差：放电收入低于充电成本，按 max(0) 返回 0")
    void should_returnZero_when_negativeSpread() {
        // 谷充 100kWh @1.05 = 105；峰放 95kWh @0.30 = 28.5；净 = -76.5 -> 0
        BigDecimal net = calc.calculate(100.0, new BigDecimal("1.05"),
                95.0, new BigDecimal("0.30"));
        assertEquals(0, BigDecimal.ZERO.compareTo(net));
    }

    @Test
    @DisplayName("充电量为 0：无成本，净收益=放电收入")
    void should_returnDischargeIncome_when_chargeKwhZero() {
        BigDecimal net = calc.calculate(0.0, new BigDecimal("0.30"),
                50.0, new BigDecimal("1.05"));
        assertEquals(0, new BigDecimal("52.50").compareTo(net));
    }

    @Test
    @DisplayName("放电量为 0：无收入，净收益=0（充电成本被 max(0) 吞掉）")
    void should_returnZero_when_dischargeKwhZero() {
        BigDecimal net = calc.calculate(100.0, new BigDecimal("0.30"),
                0.0, new BigDecimal("1.05"));
        assertEquals(0, BigDecimal.ZERO.compareTo(net));
    }
}
