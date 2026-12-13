package com.energy.tariff.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TouCoverage} 的 24 小时覆盖判定测试。
 *
 * <p>时段表没盖满一天的部分，其电量在结算里按 0 计费（少收）。判定必须精确到秒：
 * 盖满 24 小时的时段表不能被误报成缺口，真缺口也不能被折算成 0 分钟而看不出大小。</p>
 */
class TouCoverageTest {

    private static TariffPeriod period(String type, LocalTime start, LocalTime end) {
        return new TariffPeriod(type, start, end, new BigDecimal("0.50"));
    }

    @Test
    @DisplayName("盖满 24 小时（23:59:59 收口）→ 无缺口")
    void should_coverFullDay_when_periodsEndAt235959() {
        List<TariffPeriod> periods = List.of(
                period("valley", LocalTime.of(0, 0), LocalTime.of(8, 0)),
                period("peak", LocalTime.of(8, 0), LocalTime.of(12, 0)),
                period("flat", LocalTime.of(12, 0), LocalTime.of(23, 59, 59))
        );

        TouCoverage coverage = TouCoverage.of(periods);

        assertEquals(86400L, coverage.coveredSeconds());
        assertEquals(0L, coverage.gapSeconds());
        assertTrue(coverage.fullDay(), "盖满 24 小时的时段表不得报缺口");
    }

    @Test
    @DisplayName("盖满 24 小时（LocalTime.MAX / 跨天 end=00:00 收口）→ 无缺口，不误报")
    void should_coverFullDay_when_periodsEndAtDayEndSpellings() {
        TouCoverage localTimeMax = TouCoverage.of(List.of(
                period("valley", LocalTime.of(0, 0), LocalTime.of(8, 0)),
                period("peak", LocalTime.of(8, 0), LocalTime.of(12, 0)),
                period("flat", LocalTime.of(12, 0), LocalTime.MAX)
        ));
        TouCoverage crossDay = TouCoverage.of(List.of(
                period("valley", LocalTime.of(0, 0), LocalTime.of(8, 0)),
                period("peak", LocalTime.of(8, 0), LocalTime.of(12, 0)),
                period("flat", LocalTime.of(12, 0), LocalTime.MIDNIGHT)
        ));

        assertTrue(localTimeMax.fullDay(), "PG time 列 24:00 读回的写法不得误报缺口");
        assertEquals(0L, localTimeMax.gapSeconds());
        assertTrue(crossDay.fullDay(), "跨天时段 end=00:00 不得误报缺口");
        assertEquals(0L, crossDay.gapSeconds());
    }

    @Test
    @DisplayName("缺 1 秒 → 缺口精确为 1 秒（折分钟的旧写法会显示成 0 分钟）")
    void should_reportExactGap_when_oneSecondMissing() {
        List<TariffPeriod> periods = List.of(
                period("flat", LocalTime.of(0, 0, 1), LocalTime.MAX)
        );

        TouCoverage coverage = TouCoverage.of(periods);

        assertEquals(86399L, coverage.coveredSeconds());
        assertEquals(1L, coverage.gapSeconds());
        assertEquals(false, coverage.fullDay());
    }

    @Test
    @DisplayName("真缺一段（仅 08:00-12:00）→ 缺口 20 小时")
    void should_reportGap_when_periodsDoNotCoverWholeDay() {
        List<TariffPeriod> periods = List.of(
                period("peak", LocalTime.of(8, 0), LocalTime.of(12, 0))
        );

        TouCoverage coverage = TouCoverage.of(periods);

        assertEquals(14400L, coverage.coveredSeconds());
        assertEquals(72000L, coverage.gapSeconds());
        assertEquals(false, coverage.fullDay());
    }

    @Test
    @DisplayName("时段重叠：覆盖按并集算，重叠秒数单独可见（不报负数）")
    void should_reportOverlap_when_periodsOverlap() {
        List<TariffPeriod> periods = List.of(
                period("flat", LocalTime.of(0, 0), LocalTime.of(12, 0)),
                period("peak", LocalTime.of(12, 0), LocalTime.of(23, 59, 59)),
                period("valley", LocalTime.of(0, 0), LocalTime.of(8, 0))
        );

        TouCoverage coverage = TouCoverage.of(periods);

        assertEquals(86400L, coverage.coveredSeconds(), "覆盖按并集算：当天仍被盖满");
        assertEquals(0L, coverage.gapSeconds());
        assertTrue(coverage.fullDay());
        assertEquals(8 * 3600L, coverage.overlapSeconds(), "00:00-08:00 被两个时段同时兜住");
        assertTrue(coverage.overlapping());
    }

    @Test
    @DisplayName("重叠且没盖满：缺口按并集算（求和会把 18:00-24:00 的缺口算没）")
    void should_reportGapFromUnion_when_periodsOverlapAndLeaveGap() {
        List<TariffPeriod> periods = List.of(
                period("flat", LocalTime.of(0, 0), LocalTime.of(12, 0)),
                period("peak", LocalTime.of(6, 0), LocalTime.of(18, 0))
        );

        TouCoverage coverage = TouCoverage.of(periods);

        assertEquals(64800L, coverage.coveredSeconds(), "并集 = 00:00-18:00");
        assertEquals(21600L, coverage.gapSeconds(), "18:00-24:00 无人兜住");
        assertEquals(21600L, coverage.overlapSeconds(), "06:00-12:00 被两个时段同时兜住");
        assertFalse(coverage.fullDay());
        assertTrue(coverage.overlapping());
    }

    @Test
    @DisplayName("跨天时段（22:00-06:00）：尾段与头段都算在当天，覆盖 8 小时")
    void should_coverBothEnds_when_periodCrossesMidnight() {
        TouCoverage coverage = TouCoverage.of(List.of(
                period("valley", LocalTime.of(22, 0), LocalTime.of(6, 0))
        ));

        assertEquals(8 * 3600L, coverage.coveredSeconds());
        assertEquals(86400L - 8 * 3600L, coverage.gapSeconds());
        assertEquals(0L, coverage.overlapSeconds());
    }

    @Test
    @DisplayName("空时段表 → 覆盖 0 秒，缺口 24 小时")
    void should_reportFullGap_when_periodsEmpty() {
        TouCoverage coverage = TouCoverage.of(List.of());

        assertEquals(0L, coverage.coveredSeconds());
        assertEquals(86400L, coverage.gapSeconds());
        assertEquals(false, coverage.fullDay());
    }
}
