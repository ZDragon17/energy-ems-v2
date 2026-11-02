package com.energy.ai;

import com.energy.ai.model.ForecastPoint;
import com.energy.ai.service.DispatchOptimizer;
import com.energy.ai.service.DispatchOptimizer.TouWindow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 净负荷封顶测试：峰段放电不超过「负荷 − 光伏」，避免倒送电网。
 */
class NetLoadCapTest {

    private final DispatchOptimizer optimizer = new DispatchOptimizer();

    private static TouWindow window() {
        return new TouWindow(List.of(0), List.of(14, 15), new BigDecimal("0.30"), new BigDecimal("1.05"));
    }

    private static ForecastPoint p(int hour, String kw) {
        return new ForecastPoint(hour, new BigDecimal(kw));
    }

    @Test
    @DisplayName("净负荷低于额定放电功率：逐小时封顶到净负荷")
    void should_capDischargeToNetLoad_when_netLoadLower() {
        // 额定 125×70% = 87.5；净负荷 14 点 30、15 点 200
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("125"), 80, 70, window(),
                List.of(p(14, "30"), p(15, "200")));

        assertEquals(0, new BigDecimal("30.00").compareTo(r.dischargePlan().get(0).value()));
        assertEquals(0, new BigDecimal("87.50").compareTo(r.dischargePlan().get(1).value()));
        // 套利 = (30 + 87.5) × 0.75 = 88.13（逐小时累计，不是额定 × 时长）
        assertEquals(0, new BigDecimal("88.13").compareTo(r.expectedArbitrage()));
    }

    @Test
    @DisplayName("净负荷为负（光伏过剩）：放电钳到 0，不倒送")
    void should_zeroDischarge_when_negativeNetLoad() {
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("125"), 80, 70, window(),
                List.of(p(14, "-20"), p(15, "-1")));

        assertEquals(0, BigDecimal.ZERO.compareTo(r.dischargePlan().get(0).value()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.dischargePlan().get(1).value()));
        assertEquals(0, BigDecimal.ZERO.compareTo(r.expectedArbitrage()));
    }

    @Test
    @DisplayName("不传净负荷：与旧口径完全一致（向后兼容）")
    void should_keepLegacyBehavior_when_netLoadNull() {
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("125"), 80, 70, window(), null);

        assertEquals(0, new BigDecimal("87.50").compareTo(r.dischargePlan().get(0).value()));
        // 87.5 × 2h × 0.75 = 131.25
        assertEquals(0, new BigDecimal("131.25").compareTo(r.expectedArbitrage()));
    }
}
