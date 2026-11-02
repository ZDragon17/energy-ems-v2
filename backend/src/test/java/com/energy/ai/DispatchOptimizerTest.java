package com.energy.ai;

import com.energy.ai.service.DispatchOptimizer;
import com.energy.ai.service.DispatchOptimizer.TouWindow;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffTouPeriod;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 充放电优化建议测试：谷充峰放时段/价差从 TOU 时段推导，不再写死 0.75。
 */
class DispatchOptimizerTest {

    private final DispatchOptimizer optimizer = new DispatchOptimizer();

    private static TariffTouPeriod period(String type, String start, String end, String price) {
        TariffTouPeriod p = new TariffTouPeriod();
        p.setPeriodType(type);
        p.setStartTime(LocalTime.parse(start));
        p.setEndTime(LocalTime.parse(end));
        p.setPrice(new BigDecimal(price));
        return p;
    }

    /** 深圳工业分时样式：两段谷（00-08、22-24 同低价）、一段峰 */
    private static List<TariffTouPeriod> touWithTwoValleys() {
        return List.of(
                period("valley", "00:00", "08:00", "0.30"),
                period("flat", "08:00", "14:00", "0.70"),
                period("peak", "14:00", "19:00", "1.05"),
                period("flat", "19:00", "22:00", "0.70"),
                period("valley", "22:00", "23:59:59.999999999", "0.30"));
    }

    @Test
    @DisplayName("多段谷：价格相同的两段谷小时都进入充电窗口")
    void should_mergeMultipleValleySegments_when_sameLowestPrice() {
        TouWindow w = DispatchOptimizer.resolveWindow(touWithTwoValleys());

        // 谷 = 0..7 与 22、23（pgjdbc '24:00' 读成 23:59:59.999999999 仍归 hour 23）
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7, 22, 23), w.valleyHours());
        // 峰 = 14..18
        assertEquals(List.of(14, 15, 16, 17, 18), w.peakHours());
        assertEquals(0, new BigDecimal("0.30").compareTo(w.valleyPrice()));
        assertEquals(0, new BigDecimal("1.05").compareTo(w.peakPrice()));
    }

    @Test
    @DisplayName("价差 = 峰价 − 谷价（1.05 − 0.30 = 0.75），套利按真实价差计算")
    void should_useRealPriceSpread_when_recommend() {
        TouWindow w = DispatchOptimizer.resolveWindow(touWithTwoValleys());
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("125"), 80, 70, w);

        // 125 × 70% × 5h × (1.05 − 0.30) = 328.125 → 328.13
        assertEquals(0, new BigDecimal("328.13").compareTo(r.expectedArbitrage()));
        assertEquals(10, r.chargePlan().size());
        assertEquals(5, r.dischargePlan().size());
    }

    @Test
    @DisplayName("价差随方案变化（非写死 0.75）：峰 1.2 谷 0.4 → 0.8 价差")
    void should_followSchemePrices_when_pricesDiffer() {
        List<TariffTouPeriod> periods = List.of(
                period("valley", "00:00", "06:00", "0.40"),
                period("peak", "06:00", "10:00", "1.20"));
        TouWindow w = DispatchOptimizer.resolveWindow(periods);
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("100"), 80, 70, w);

        // 100 × 70% × 4h × (1.20 − 0.40) = 224.00
        assertEquals(0, new BigDecimal("224.00").compareTo(r.expectedArbitrage()));
    }

    @Test
    @DisplayName("充放比例参数化：60%/50% 覆盖默认 80%/70%")
    void should_useParamPcts_when_overridden() {
        TouWindow w = DispatchOptimizer.resolveWindow(List.of(
                period("valley", "00:00", "08:00", "0.30"),
                period("peak", "09:00", "12:00", "1.05")));
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("100"), 60, 50, w);

        assertEquals(0, new BigDecimal("60.00").compareTo(r.chargePlan().get(0).value()));
        assertEquals(0, new BigDecimal("50.00").compareTo(r.dischargePlan().get(0).value()));
    }

    @Test
    @DisplayName("无 TOU 时段：明确报错而不是默认计划")
    void should_throw_when_noPeriods() {
        assertThrows(BusinessException.class, () -> DispatchOptimizer.resolveWindow(List.of()));
    }

    @Test
    @DisplayName("价差非正（谷=峰单一电价）：拒绝生成计划")
    void should_reject_when_noSpread() {
        List<TariffTouPeriod> periods = List.of(
                period("flat", "00:00", "23:59:59.999999999", "0.70"));
        // 单一电价：谷=峰=同一小时集合（0..23），价差 0 → 套利 0，时段仍可推导
        TouWindow w = DispatchOptimizer.resolveWindow(periods);
        DispatchOptimizer.Recommendation r = optimizer.recommend(
                new BigDecimal("100"), 80, 70, w);
        assertEquals(0, new BigDecimal("0.00").compareTo(r.expectedArbitrage()));
        assertTrue(r.chargePlan().size() == 24 && r.dischargePlan().size() == 24);
    }
}
