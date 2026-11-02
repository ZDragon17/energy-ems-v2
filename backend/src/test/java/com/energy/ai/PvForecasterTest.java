package com.energy.ai;

import com.energy.ai.model.ForecastPoint;
import com.energy.ai.model.ForecastResult;
import com.energy.ai.service.ForecastAccuracy;
import com.energy.ai.service.PvForecaster;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 光伏预测测试：历史校准优先、样本不足退回理论曲线、MAPE 跳过零值。
 */
class PvForecasterTest {

    private final PvForecaster forecaster = new PvForecaster();

    private static Map<Integer, BigDecimal> pvHours(double noonKw) {
        Map<Integer, BigDecimal> m = new HashMap<>();
        for (int h = 6; h <= 18; h++) {
            m.put(h, BigDecimal.valueOf(noonKw));
        }
        return m;
    }

    @Test
    @DisplayName("有 ≥2 个有发电历史日：basis=history-calibrated，夜间为 0")
    void should_useHistoryCalibration_when_sufficientHistory() {
        LocalDate target = LocalDate.of(2026, 10, 26);
        Map<LocalDate, Map<Integer, BigDecimal>> history = Map.of(
                LocalDate.of(2026, 10, 25), pvHours(60),
                LocalDate.of(2026, 10, 24), pvHours(60));

        ForecastResult r = forecaster.forecast(new BigDecimal("100"), history, target);

        assertEquals("history-calibrated", r.basis());
        assertEquals(2, r.sampleDays());
        assertEquals(0, BigDecimal.ZERO.compareTo(r.points().get(2).value()));
        assertEquals(0, BigDecimal.valueOf(60).compareTo(r.points().get(12).value()));
    }

    @Test
    @DisplayName("历史不足：退回理论曲线并如实标注 theoretical（sampleDays=0）")
    void should_fallBackToTheoretical_when_insufficientHistory() {
        LocalDate target = LocalDate.of(2026, 10, 26);
        Map<LocalDate, Map<Integer, BigDecimal>> history = Map.of(
                LocalDate.of(2026, 10, 25), pvHours(60)); // 仅 1 天

        ForecastResult r = forecaster.forecast(new BigDecimal("100"), history, target);

        assertEquals("theoretical", r.basis());
        assertEquals(0, r.sampleDays());
        // 理论钟形曲线正午最高：100 × 0.85 × 1.0 = 85
        assertEquals(0, new BigDecimal("85.00").compareTo(r.points().get(12).value()));
    }

    @Test
    @DisplayName("全天无发电的离线日被剔除，不毒化校准")
    void should_excludeZeroDays_when_calibrating() {
        LocalDate target = LocalDate.of(2026, 10, 26);
        Map<LocalDate, Map<Integer, BigDecimal>> history = new HashMap<>();
        history.put(LocalDate.of(2026, 10, 25), pvHours(60));
        history.put(LocalDate.of(2026, 10, 24), new HashMap<>()); // 离线日全 0

        ForecastResult r = forecaster.forecast(new BigDecimal("100"), history, target);

        // 离线日剔除后只剩 1 天 → 退回理论
        assertEquals("theoretical", r.basis());
    }

    @Test
    @DisplayName("历史均值超过装机容量时截断到容量")
    void should_capAtCapacity_when_historyExceedsCapacity() {
        LocalDate target = LocalDate.of(2026, 10, 26);
        Map<LocalDate, Map<Integer, BigDecimal>> history = Map.of(
                LocalDate.of(2026, 10, 25), pvHours(150),
                LocalDate.of(2026, 10, 24), pvHours(150));

        ForecastResult r = forecaster.forecast(new BigDecimal("100"), history, target);

        for (ForecastPoint p : r.points()) {
            assertTrue(p.value().compareTo(new BigDecimal("100")) <= 0);
        }
    }

    @Test
    @DisplayName("MAPE：实测为 0 的小时跳过（光伏夜间不产生除零放大）")
    void should_skipZeroActualHours_inMape() {
        List<ForecastPoint> forecast = List.of(
                new ForecastPoint(2, BigDecimal.ZERO),       // 夜间：预测 0 实测 0 → 跳过
                new ForecastPoint(12, new BigDecimal("90")),  // |90-100|/100 = 10%
                new ForecastPoint(13, new BigDecimal("110"))); // |110-100|/100 = 10%
        Map<Integer, BigDecimal> actual = Map.of(
                2, BigDecimal.ZERO,
                12, new BigDecimal("100"),
                13, new BigDecimal("100"));

        ForecastAccuracy.Mape m = ForecastAccuracy.mape(forecast, actual);

        assertEquals(2, m.hours());
        assertEquals(0, new BigDecimal("10.00").compareTo(m.value()));
    }

    @Test
    @DisplayName("全部实测为 0：MAPE 为 null（无可比小时），不返回无穷大")
    void should_returnNullMape_when_allActualZero() {
        List<ForecastPoint> forecast = List.of(new ForecastPoint(2, BigDecimal.ZERO));
        ForecastAccuracy.Mape m = ForecastAccuracy.mape(forecast, Map.of(2, BigDecimal.ZERO));
        assertNull(m.value());
        assertEquals(0, m.hours());
    }
}
