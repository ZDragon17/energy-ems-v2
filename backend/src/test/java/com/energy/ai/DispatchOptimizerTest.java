package com.energy.ai;

import com.energy.ai.service.DispatchOptimizer;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 充放电优化建议测试。
 */
class DispatchOptimizerTest {

    private final DispatchOptimizer optimizer = new DispatchOptimizer();

    @Test
    void should_charge_in_valley_hours_when_recommend() {
        DispatchOptimizer.Recommendation r = optimizer.recommend(new BigDecimal("125"));
        // 谷段 8 小时
        assertEquals(8, r.chargePlan().size());
        // 峰段 8 小时
        assertEquals(8, r.dischargePlan().size());
    }

    @Test
    void should_have_positive_arbitrage_when_peak_price_higher_than_valley() {
        DispatchOptimizer.Recommendation r = optimizer.recommend(new BigDecimal("125"));
        assertTrue(r.expectedArbitrage().compareTo(BigDecimal.ZERO) > 0);
    }

    @Test
    void should_scale_proportionally_when_battery_changes() {
        DispatchOptimizer.Recommendation small = optimizer.recommend(new BigDecimal("100"));
        DispatchOptimizer.Recommendation large = optimizer.recommend(new BigDecimal("200"));
        assertTrue(large.expectedArbitrage().compareTo(small.expectedArbitrage()) > 0);
    }
}
