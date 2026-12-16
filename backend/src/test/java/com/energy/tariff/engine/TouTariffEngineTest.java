package com.energy.tariff.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * {@link TouTariffEngine} 单元测试。
 *
 * <p>纯 POJO 测试，不启动 Spring 上下文、不连数据库。
 * 覆盖：典型 3 段 TOU 计费、边界整点归属、空列表/全 0 输入。</p>
 */
class TouTariffEngineTest {

    private final TouTariffEngine engine = new TouTariffEngine();

    /** 标准时段：peak 09-12 @1.05，flat 12-19 @0.65，valley 00-08 @0.30。 */
    private List<TariffPeriod> standardPeriods() {
        return List.of(
                new TariffPeriod("peak", LocalTime.of(9, 0), LocalTime.of(12, 0), new BigDecimal("1.05")),
                new TariffPeriod("flat", LocalTime.of(12, 0), LocalTime.of(19, 0), new BigDecimal("0.65")),
                new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(8, 0), new BigDecimal("0.30"))
        );
    }

    @Test
    @DisplayName("典型3段TOU：valley=10 peak=20 flat=8 电费=29.20")
    void should_correctBill_when_standardThreePeriods() {
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 2, 0), 10.0),   // valley
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 10, 0), 20.0),  // peak
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 15, 0), 5.0),  // flat
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 18, 30), 3.0)   // flat（在 12-19 内）
        );

        TouBillResult r = engine.calculate(standardPeriods(), intervals);

        assertEquals(20.0, r.peakKwh(), 1e-9);
        assertEquals(8.0, r.flatKwh(), 1e-9);
        assertEquals(10.0, r.valleyKwh(), 1e-9);
        // 10*0.30 + 20*1.05 + 8*0.65 = 3 + 21 + 5.20 = 29.20
        assertEquals(0, new BigDecimal("29.20").compareTo(r.energyFee()));
    }

    @Test
    @DisplayName("边界整点 09:00 命中 peak（左闭右开）")
    void should_assignPeak_when_timeExactlyAtNine() {
        // 用 valley 00-09、peak 09-12 的配置，让 09:00 成为 peak 起点
        List<TariffPeriod> periods = List.of(
                new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(9, 0), new BigDecimal("0.30")),
                new TariffPeriod("peak", LocalTime.of(9, 0), LocalTime.of(12, 0), new BigDecimal("1.05"))
        );
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 9, 0), 1.0)
        );

        TouBillResult r = engine.calculate(periods, intervals);

        assertEquals(1.0, r.peakKwh(), 1e-9);
        assertEquals(0.0, r.valleyKwh(), 1e-9);
        assertEquals(0, new BigDecimal("1.05").compareTo(r.energyFee()));
    }

    @Test
    @DisplayName("边界 08:59 命中 valley（peak 起点前一刻）")
    void should_assignValley_when_timeBeforeNine() {
        List<TariffPeriod> periods = List.of(
                new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(9, 0), new BigDecimal("0.30")),
                new TariffPeriod("peak", LocalTime.of(9, 0), LocalTime.of(12, 0), new BigDecimal("1.05"))
        );
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 8, 59), 1.0)
        );

        TouBillResult r = engine.calculate(periods, intervals);

        assertEquals(1.0, r.valleyKwh(), 1e-9);
        assertEquals(0.0, r.peakKwh(), 1e-9);
        assertEquals(0, new BigDecimal("0.30").compareTo(r.energyFee()));
    }

    @Test
    @DisplayName("空 intervals 列表不抛异常且结果全 0")
    void should_notThrow_when_intervalsEmpty() {
        assertDoesNotThrow(() -> {
            TouBillResult r = engine.calculate(standardPeriods(), List.of());
            assertEquals(0.0, r.peakKwh(), 1e-9);
            assertEquals(0.0, r.flatKwh(), 1e-9);
            assertEquals(0.0, r.valleyKwh(), 1e-9);
            assertEquals(0, BigDecimal.ZERO.compareTo(r.energyFee()));
        });
    }

    @Test
    @DisplayName("全 0 电量区间不抛异常")
    void should_notThrow_when_allKwhZero() {
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 2, 0), 0.0),
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 10, 0), 0.0)
        );

        assertDoesNotThrow(() -> {
            TouBillResult r = engine.calculate(standardPeriods(), intervals);
            assertEquals(0.0, r.totalKwh(), 1e-9);
            assertEquals(0, BigDecimal.ZERO.compareTo(r.energyFee()));
        });
    }

    /**
     * 「时段到 24:00」的两种写法都必须盖住当日最后一刻：
     * API 强制的 23:59:59 与 PG time 列 24:00 读回的 LocalTime.MAX。
     */
    private static List<TariffPeriod> fullDayPeriods(LocalTime flatEnd) {
        return List.of(
                new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(8, 0), new BigDecimal("0.30")),
                new TariffPeriod("peak", LocalTime.of(8, 0), LocalTime.of(12, 0), new BigDecimal("1.05")),
                new TariffPeriod("flat", LocalTime.of(12, 0), flatEnd, new BigDecimal("0.50"))
        );
    }

    @Test
    @DisplayName("跨午夜守恒：平段 12:00→23:59:59 收口时，23:59:59 的电量记平段（不再按 0 计）")
    void should_billMidnightTail_when_flatEndsAt235959() {
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 23, 59, 59), 1.0)
        );

        TouBillResult r = engine.calculate(fullDayPeriods(LocalTime.of(23, 59, 59)), intervals);

        assertEquals(1.0, r.flatKwh(), 1e-9, "23:59:59 的尾段必须命中平段");
        assertEquals(0, new BigDecimal("0.50").compareTo(r.energyFee()));
        assertEquals(1.0, r.totalKwh(), 1e-9, "盖满 24h 的时段表不应有电量被按 0 计");
    }

    @Test
    @DisplayName("跨午夜守恒：平段 12:00→LocalTime.MAX（PG 24:00 读回）收口时电量全部计费")
    void should_billMidnightTail_when_flatEndsAtLocalTimeMax() {
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 23, 59, 59), 1.0),
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 23, 59, 59, 999_999_999), 1.0)
        );

        TouBillResult r = engine.calculate(fullDayPeriods(LocalTime.MAX), intervals);

        assertEquals(2.0, r.flatKwh(), 1e-9);
        assertEquals(2.0, r.totalKwh(), 1e-9, "总量守恒：不得有电量被漏计");
        assertEquals(0, new BigDecimal("1.00").compareTo(r.energyFee()));
    }

    @Test
    @DisplayName("时段表真缺一段时仍按 0 计并留痕（不因午夜收口改动掩盖覆盖缺口）")
    void should_keepGapUnbilled_when_periodsDoNotCoverWholeDay() {
        List<TariffPeriod> gapPeriods = List.of(
                new TariffPeriod("peak", LocalTime.of(8, 0), LocalTime.of(12, 0), new BigDecimal("1.05"))
        );
        List<IntervalEnergy> intervals = List.of(
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 10, 0), 5.0),
                new IntervalEnergy(LocalDateTime.of(2026, 10, 29, 20, 0), 3.0)
        );

        TouBillResult r = engine.calculate(gapPeriods, intervals);

        assertEquals(5.0, r.peakKwh(), 1e-9);
        assertEquals(5.0, r.totalKwh(), 1e-9, "缺口电量按 0 计、不进峰平谷合计");
        assertEquals(0, new BigDecimal("5.25").compareTo(r.energyFee()), "缺口部分不产生电费");
    }
}
