package com.energy.revenue.calc;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link InvestmentCalculator} 单元测试。
 *
 * <p>覆盖：100万/5万=20 个月、月收益 0 抛 {@link BusinessException}。</p>
 */
class InvestmentCalculatorTest {

    private final InvestmentCalculator calc = new InvestmentCalculator();

    @Test
    @DisplayName("投资100万、月收益5万 -> 20 个月回本")
    void should_return20_when_investment1MMonthly50k() {
        int months = calc.paybackMonths(1_000_000.0, 50_000.0);
        assertEquals(20, months);
    }

    @Test
    @DisplayName("投资100万、月收益3万 -> ceil(33.33)=34 个月")
    void should_ceil_when_notExactMultiple() {
        int months = calc.paybackMonths(1_000_000.0, 30_000.0);
        assertEquals(34, months);
    }

    @Test
    @DisplayName("月收益为 0：抛 BusinessException")
    void should_throw_when_monthlyRevenueZero() {
        assertThrows(BusinessException.class,
                () -> calc.paybackMonths(1_000_000.0, 0.0));
    }

    @Test
    @DisplayName("月收益为负：抛 BusinessException")
    void should_throw_when_monthlyRevenueNegative() {
        assertThrows(BusinessException.class,
                () -> calc.paybackMonths(1_000_000.0, -1000.0));
    }
}
