package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;
import com.energy.ai.model.ForecastResult;
import com.energy.ai.service.LoadForecaster;
import com.energy.common.exception.BusinessException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 负荷预测测试：同日型筛选 + 近期指数加权 + 样本不足退化。
 */
class LoadForecasterTest {

    private final LoadForecaster forecaster = new LoadForecaster();

    private static Map<LocalDate, Map<Integer, BigDecimal>> daily(Object... kv) {
        Map<LocalDate, Map<Integer, BigDecimal>> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            @SuppressWarnings("unchecked")
            Map<Integer, BigDecimal> hours = (Map<Integer, BigDecimal>) kv[i + 1];
            m.put((LocalDate) kv[i], hours);
        }
        return m;
    }

    private static Map<Integer, BigDecimal> hours(int h0to23constant) {
        Map<Integer, BigDecimal> m = new HashMap<>();
        for (int h = 0; h < 24; h++) {
            m.put(h, BigDecimal.valueOf(h0to23constant));
        }
        return m;
    }

    @Test
    @DisplayName("工作日预测只用工作日历史：周末低负荷不会拉低周一")
    void should_useSameDayTypeHistory_when_weekdayTarget() {
        // 目标 2026-10-26 周一；历史含周末（低 100）与工作日（高 200）
        LocalDate target = LocalDate.of(2026, 10, 26);
        Map<LocalDate, Map<Integer, BigDecimal>> history = daily(
                LocalDate.of(2026, 10, 25), hours(100), // 周日
                LocalDate.of(2026, 10, 24), hours(100), // 周六
                LocalDate.of(2026, 10, 23), hours(200), // 周五
                LocalDate.of(2026, 10, 22), hours(220), // 周四
                LocalDate.of(2026, 10, 21), hours(240)); // 周三

        ForecastResult r = forecaster.forecast(history, target);

        assertEquals("weekday-weighted", r.basis());
        assertEquals(3, r.sampleDays());
        // 全部样本都是工作日 → 预测在 [200,240]，绝不会被 100 拉低
        for (ForecastPoint p : r.points()) {
            assertTrue(p.value().doubleValue() >= 200 && p.value().doubleValue() <= 240,
                    "hour " + p.hour() + " value " + p.value());
        }
    }

    @Test
    @DisplayName("同日型样本不足 2 天：退化为近 7 天加权并如实标注 recent-weighted")
    void should_fallbackToRecentWeighted_when_sameTypeInsufficient() {
        // 目标周日；历史上只有一个周日
        LocalDate target = LocalDate.of(2026, 10, 25);
        Map<LocalDate, Map<Integer, BigDecimal>> history = daily(
                LocalDate.of(2026, 10, 24), hours(100), // 周六（同日型但仅 1 天）
                LocalDate.of(2026, 10, 23), hours(200),
                LocalDate.of(2026, 10, 22), hours(200));

        ForecastResult r = forecaster.forecast(history, target);

        assertEquals("recent-weighted", r.basis());
        assertEquals(3, r.sampleDays());
        // 周六最近、权重最高，预测应显著低于纯工作日 200
        assertTrue(r.points().get(0).value().doubleValue() < 200);
    }

    @Test
    @DisplayName("无历史数据：422 报错而不是返回编造值")
    void should_throw422_when_noHistory() {
        LocalDate target = LocalDate.of(2026, 10, 26);
        BusinessException e = assertThrows(BusinessException.class,
                () -> forecaster.forecast(Map.of(), target));
        assertEquals(422, e.getCode());
    }

    @Test
    @DisplayName("近期加权：最近一天权重最大，预测偏向近端")
    void should_weightRecentDaysHigher() {
        Map<LocalDate, Map<Integer, BigDecimal>> daily = daily(
                LocalDate.of(2026, 10, 1), hours(100),
                LocalDate.of(2026, 10, 2), hours(300));
        List<ForecastPoint> points = RecencyWeighting.weightedHourly(daily,
                List.of(LocalDate.of(2026, 10, 2), LocalDate.of(2026, 10, 1)));
        // 0.7^0*300 + 0.7^1*100 / (1+0.7) = (300+70)/1.7 = 217.65
        assertEquals(0, new BigDecimal("217.65").compareTo(points.get(0).value()));
    }

    @Test
    @DisplayName("某小时全部样本缺失：按 0 兜底而不是 NaN/崩溃")
    void should_zeroMissingHour_when_allSamplesLackHour() {
        Map<Integer, BigDecimal> partial = new HashMap<>();
        partial.put(8, BigDecimal.TEN); // 只有 8 点有值
        Map<LocalDate, Map<Integer, BigDecimal>> daily = daily(LocalDate.of(2026, 10, 1), partial);
        List<ForecastPoint> points = RecencyWeighting.weightedHourly(daily,
                List.of(LocalDate.of(2026, 10, 1)));
        assertEquals(0, BigDecimal.ZERO.compareTo(points.get(0).value()));
        assertEquals(0, BigDecimal.TEN.compareTo(points.get(8).value()));
    }
}
