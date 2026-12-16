package com.energy.tariff.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TariffPeriod} 的「到午夜」语义测试。
 *
 * <p>平台对「时段到 24:00」有三种等价写法（API 的 23:59:59、PG time 列的 24:00
 * 读回的 LocalTime.MAX、跨天时段的 end=00:00），必须统一按覆盖到当日最后一刻理解，
 * 否则时段末尾会剩下一段命中不了的电量（每日少计约 1 秒电量）。</p>
 */
class TariffPeriodTest {

    @Test
    @DisplayName("23:59:59 收口写法 = 到午夜（API 强制写法）")
    void should_endAtDayEnd_when_endIs235959() {
        TariffPeriod p = new TariffPeriod("flat", LocalTime.of(12, 0), LocalTime.of(23, 59, 59),
                new BigDecimal("0.50"));

        assertTrue(p.endsAtDayEnd());
        assertEquals(12 * 3600L, p.coveredSeconds());
        assertTrue(p.contains(LocalTime.of(23, 59, 59)), "23:59:59 本身必须落在时段内");
        assertFalse(p.contains(LocalTime.of(11, 59, 59)));
    }

    @Test
    @DisplayName("LocalTime.MAX 收口写法（PG time 列 24:00 读回）= 到午夜")
    void should_endAtDayEnd_when_endIsLocalTimeMax() {
        TariffPeriod p = new TariffPeriod("flat", LocalTime.of(12, 0), LocalTime.MAX,
                new BigDecimal("0.50"));

        assertTrue(p.endsAtDayEnd());
        assertEquals(12 * 3600L, p.coveredSeconds());
        assertTrue(p.contains(LocalTime.of(23, 59, 59)));
        assertTrue(p.contains(LocalTime.MAX));
    }

    @Test
    @DisplayName("跨天时段 end=00:00 = 到午夜；22:00-06:00 这类跨天时段不是")
    void should_endAtDayEnd_only_forMidnightClose_when_crossDay() {
        TariffPeriod toMidnight = new TariffPeriod("flat", LocalTime.of(19, 0), LocalTime.MIDNIGHT,
                new BigDecimal("0.65"));
        TariffPeriod crossDay = new TariffPeriod("valley", LocalTime.of(22, 0), LocalTime.of(6, 0),
                new BigDecimal("0.30"));

        assertTrue(toMidnight.endsAtDayEnd());
        assertEquals(5 * 3600L, toMidnight.coveredSeconds());
        assertFalse(crossDay.endsAtDayEnd());
        assertEquals(8 * 3600L, crossDay.coveredSeconds(), "22:00→次日06:00 共 8 小时");
    }

    @Test
    @DisplayName("普通时段不受影响：覆盖时长与命中边界按右开区间")
    void should_keepNormalSemantics_when_regularPeriod() {
        TariffPeriod p = new TariffPeriod("peak", LocalTime.of(9, 0), LocalTime.of(12, 0),
                new BigDecimal("1.05"));

        assertFalse(p.endsAtDayEnd());
        assertEquals(3 * 3600L, p.coveredSeconds());
        assertTrue(p.contains(LocalTime.of(9, 0)));
        assertFalse(p.contains(LocalTime.of(12, 0)), "右开区间：end 本身不命中");
        assertFalse(p.contains(LocalTime.of(23, 59, 59)));
    }

    @Test
    @DisplayName("带亚秒的 23:59:59.5 不算「到午夜」（截断成 86399 会把末尾 1 秒算成已覆盖）")
    void should_notEndAtDayEnd_when_endHasSubSecond() {
        TariffPeriod sameDay = new TariffPeriod("flat", LocalTime.of(12, 0),
                LocalTime.of(23, 59, 59, 500_000_000), new BigDecimal("0.50"));
        TariffPeriod crossDay = new TariffPeriod("flat", LocalTime.of(19, 0),
                LocalTime.of(0, 0, 0, 500_000_000), new BigDecimal("0.65"));

        assertFalse(sameDay.endsAtDayEnd(), "23:59:59.5 距午夜还差半秒，不是午夜收口");
        assertEquals(11 * 3600L + 59 * 60L + 59L, sameDay.coveredSeconds(),
                "按整秒截断到 23:59:59");
        assertFalse(crossDay.endsAtDayEnd(), "跨天的 00:00:00.5 同样不是午夜收口");
    }
}
