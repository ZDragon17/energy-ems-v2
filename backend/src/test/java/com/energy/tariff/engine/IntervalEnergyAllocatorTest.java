package com.energy.tariff.engine;

import com.energy.tariff.engine.IntervalEnergyAllocator.DaySplit;
import com.energy.tariff.engine.IntervalEnergyAllocator.Reading;
import com.energy.tariff.engine.IntervalEnergyAllocator.Segment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IntervalEnergyAllocator} 纯函数测试：F4 已获业务确认的计量口径
 * （相邻区间按时长线性分配、TOU 边界/午夜切分、守恒、缺数/回零/同刻冲突拒绝）。
 */
class IntervalEnergyAllocatorTest {

    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 1, 0, 0);
    private static final Duration MAX_GAP = Duration.ofMinutes(60);

    /** 与 V2 种子一致的深圳分时边界（谷 00-08 / 平 08-09、12-14、19-24 / 峰 09-12、14-19） */
    private static final List<TariffPeriod> PERIODS = List.of(
            new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(8, 0), new BigDecimal("0.30")),
            new TariffPeriod("flat", LocalTime.of(8, 0), LocalTime.of(9, 0), new BigDecimal("0.65")),
            new TariffPeriod("peak", LocalTime.of(9, 0), LocalTime.of(12, 0), new BigDecimal("1.05")),
            new TariffPeriod("flat", LocalTime.of(12, 0), LocalTime.of(14, 0), new BigDecimal("0.65")),
            new TariffPeriod("peak", LocalTime.of(14, 0), LocalTime.of(19, 0), new BigDecimal("1.05")),
            new TariffPeriod("flat", LocalTime.of(19, 0), LocalTime.of(0, 0), new BigDecimal("0.65")));

    private static Reading at(int hour, int minute, String value) {
        return new Reading(LocalDateTime.of(DAY.toLocalDate(), LocalTime.of(hour, minute)), new BigDecimal(value));
    }

    private static Reading nextMidnight(String value) {
        return new Reading(DAY.plusDays(1), new BigDecimal(value));
    }

    private static BigDecimal total(List<Segment> segments) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Segment s : segments) {
            sum = sum.add(s.kwh());
        }
        return sum;
    }

    private static List<Segment> segmentsStartingAt(DaySplit split, LocalDateTime start) {
        return split.segments().stream().filter(s -> s.start().equals(start)).toList();
    }

    @Test
    @DisplayName("30 分钟读数 0→24：24 小时逐小时各 1 kWh，总量严格 24（守恒、首尾不漏）")
    void should_conserve24Kwh_when_halfHourReadings() {
        List<Reading> readings = new ArrayList<>();
        readings.add(at(0, 0, "0"));
        for (int i = 1; i <= 48; i++) {
            LocalDateTime t = DAY.plusMinutes(30L * i);
            readings.add(new Reading(t, new BigDecimal("0.5").multiply(BigDecimal.valueOf(i))));
        }

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertTrue(split.complete(), "完整连续采样应可分配: " + split.rejectReason());
        assertEquals(0, new BigDecimal("24").compareTo(total(split.segments())), "总量必须守恒为 24 kWh");
        for (int h = 0; h < 24; h++) {
            BigDecimal hourSum = BigDecimal.ZERO;
            for (Segment s : split.segments()) {
                if (s.start().getHour() == h && s.start().toLocalDate().equals(DAY.toLocalDate())) {
                    hourSum = hourSum.add(s.kwh());
                }
            }
            assertEquals(0, BigDecimal.ONE.compareTo(hourSum), "hour=" + h + " 应恰为 1 kWh，实际 " + hourSum);
        }
    }

    @Test
    @DisplayName("08:45=100 → 09:15=110 跨价：谷/平 08:45 段 5 kWh，峰 09:00 段 5 kWh")
    void should_splitFiveFive_when_crossingPriceBoundaryAt0900() {
        List<Reading> readings = new ArrayList<>();
        readings.add(at(0, 0, "0"));
        for (int h = 1; h <= 8; h++) {
            readings.add(at(h, 0, String.valueOf(10 * h)));
        }
        readings.add(at(8, 45, "100"));
        readings.add(at(9, 15, "110"));
        for (int h = 10; h <= 23; h++) {
            readings.add(at(h, 0, String.valueOf(110 + 10 * (h - 9))));
        }
        readings.add(nextMidnight("250"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertTrue(split.complete(), split.rejectReason());
        List<Segment> flatPart = segmentsStartingAt(split, LocalDateTime.of(DAY.toLocalDate(), LocalTime.of(8, 45)));
        assertEquals(1, flatPart.size(), "08:45 应起一段（平段）");
        assertEquals(0, new BigDecimal("5").compareTo(flatPart.get(0).kwh()), "08:45→09:00 应分得 5 kWh");
        assertEquals(LocalTime.of(9, 0), flatPart.get(0).end().toLocalTime());

        List<Segment> peakPart = segmentsStartingAt(split, LocalDateTime.of(DAY.toLocalDate(), LocalTime.of(9, 0)));
        assertEquals(1, peakPart.size(), "09:00 应起一段（峰段）");
        assertEquals(0, new BigDecimal("5").compareTo(peakPart.get(0).kwh()), "09:00→09:15 应分得 5 kWh");
        assertEquals(0, new BigDecimal("250").compareTo(total(split.segments())), "全日总量守恒");
    }

    @Test
    @DisplayName("23:30=100 → 次日 00:30=102：两日各分 1 kWh，不重复计 2")
    void should_splitOneEachDay_when_pairCrossesMidnight() {
        List<Reading> dayOne = new ArrayList<>();
        dayOne.add(at(0, 0, "0"));
        for (int h = 1; h <= 23; h++) {
            dayOne.add(at(h, 0, String.valueOf(4 * h)));
        }
        dayOne.add(at(23, 30, "100"));
        dayOne.add(new Reading(DAY.plusDays(1).plusMinutes(30), new BigDecimal("102")));
        DaySplit first = IntervalEnergyAllocator.split(dayOne, DAY, MAX_GAP, PERIODS);
        assertTrue(first.complete(), first.rejectReason());
        // 当日窗口 [00:00,24:00) 分得闭口前 1 kWh：总量 = 100（读数差）+ 跨午夜一半 1 = 101
        assertEquals(0, new BigDecimal("101").compareTo(total(first.segments())));

        List<Reading> dayTwo = new ArrayList<>();
        dayTwo.add(at(23, 30, "100"));
        dayTwo.add(new Reading(DAY.plusDays(1).plusMinutes(30), new BigDecimal("102")));
        for (int h = 1; h <= 23; h++) {
            dayTwo.add(new Reading(DAY.plusDays(1).withHour(h).withMinute(0), new BigDecimal("102")));
        }
        dayTwo.add(new Reading(DAY.plusDays(2), new BigDecimal("102")));
        DaySplit second = IntervalEnergyAllocator.split(dayTwo, DAY.plusDays(1), MAX_GAP, PERIODS);
        assertTrue(second.complete(), second.rejectReason());
        assertEquals(0, BigDecimal.ONE.compareTo(total(second.segments())), "次日只分得 00:00→00:30 的 1 kWh");
        // 跨午夜总增量 2 kWh 被两日各分 1，不重复计 2+2
    }

    @Test
    @DisplayName("日末无封口读数：拒绝（不外推补量）")
    void should_reject_when_noRightBracket() {
        List<Reading> readings = List.of(at(0, 0, "100"), at(23, 30, "110"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertFalse(split.complete());
        assertTrue(split.rejectReason().contains("日末无封口读数"), split.rejectReason());
    }

    @Test
    @DisplayName("日初无基线读数：拒绝（不外推补量）")
    void should_reject_when_noLeftBracket() {
        List<Reading> readings = List.of(at(8, 0, "100"), nextMidnight("180"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertFalse(split.complete());
        assertTrue(split.rejectReason().contains("日初无基线读数"), split.rejectReason());
    }

    @Test
    @DisplayName("相邻间隔超过 60 分钟：拒绝")
    void should_reject_when_gapExceedsMax() {
        List<Reading> readings = List.of(at(0, 0, "0"), at(2, 0, "20"), nextMidnight("200"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertFalse(split.complete());
        assertTrue(split.rejectReason().contains("间隔超限"), split.rejectReason());
    }

    @Test
    @DisplayName("间隔恰为 60 分钟：允许（整点对账阈值）")
    void should_allowGapExactlyMax() {
        List<Reading> readings = new ArrayList<>();
        readings.add(at(0, 0, "0"));
        for (int h = 1; h <= 24; h++) {
            readings.add(new Reading(DAY.plusHours(h), new BigDecimal(10 * h)));
        }

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertTrue(split.complete(), split.rejectReason());
        assertEquals(0, new BigDecimal("240").compareTo(total(split.segments())));
    }

    @Test
    @DisplayName("累计读数回退（换表/回零）：拒绝，不钳 0 静默接续")
    void should_reject_when_meterResets() {
        List<Reading> readings = List.of(at(0, 0, "100"), at(1, 0, "5"), nextMidnight("6"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertFalse(split.complete());
        assertTrue(split.rejectReason().contains("回退"), split.rejectReason());
    }

    @Test
    @DisplayName("同刻不同值：拒绝")
    void should_reject_when_sameTimestampConflicts() {
        List<Reading> readings = List.of(
                at(0, 0, "100"),
                at(1, 0, "110"),
                new Reading(DAY.plusHours(1), new BigDecimal("111")),
                nextMidnight("120"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertFalse(split.complete());
        assertTrue(split.rejectReason().contains("同刻读数冲突"), split.rejectReason());
    }

    @Test
    @DisplayName("两块并列表各自差分求和：不跨表差分、不跨表钳制")
    void should_sumPerMeter_when_parallelMeters() {
        List<Reading> meterA = new ArrayList<>();
        List<Reading> meterB = new ArrayList<>();
        for (int h = 0; h <= 24; h++) {
            meterA.add(new Reading(DAY.plusHours(h), new BigDecimal(100 + h)));
            meterB.add(new Reading(DAY.plusHours(h), new BigDecimal(5000 + h)));
        }

        DaySplit splitA = IntervalEnergyAllocator.split(meterA, DAY, MAX_GAP, PERIODS);
        DaySplit splitB = IntervalEnergyAllocator.split(meterB, DAY, MAX_GAP, PERIODS);

        assertTrue(splitA.complete(), splitA.rejectReason());
        assertTrue(splitB.complete(), splitB.rejectReason());
        assertEquals(0, new BigDecimal("24").compareTo(total(splitA.segments())));
        assertEquals(0, new BigDecimal("24").compareTo(total(splitB.segments())));
        // 跨表差分会得出约 4900 kWh；分表差分后合计 48
        assertEquals(0, new BigDecimal("48")
                .compareTo(total(splitA.segments()).add(total(splitB.segments()))));
    }

    @Test
    @DisplayName("同刻同值重投：去重后正常分配")
    void should_dedup_when_sameTimestampSameValue() {
        List<Reading> readings = new ArrayList<>();
        readings.add(at(0, 0, "100"));
        readings.add(at(1, 0, "110"));
        readings.add(new Reading(DAY.plusHours(1), new BigDecimal("110.00"))); // 同刻同值重投
        for (int h = 2; h <= 23; h++) {
            readings.add(at(h, 0, "110"));
        }
        readings.add(nextMidnight("120"));

        DaySplit split = IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, PERIODS);

        assertTrue(split.complete(), split.rejectReason());
        assertEquals(0, new BigDecimal("20").compareTo(total(split.segments())), "重复上报不得多加电量");
    }

    /**
     * 「时段到 24:00」的两种写法都必须不切出落在时段之外的尾段：
     * 否则尾段起点命中不了时段（按 0 计费），每日固定少计约 1 秒电量
     * （模拟闭环验收问题 2 的根因）。
     */
    private static List<TariffPeriod> dayEndPeriods(LocalTime flatEnd) {
        return List.of(
                new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(8, 0), new BigDecimal("0.30")),
                new TariffPeriod("peak", LocalTime.of(8, 0), LocalTime.of(12, 0), new BigDecimal("1.05")),
                new TariffPeriod("flat", LocalTime.of(12, 0), flatEnd, new BigDecimal("0.50"))
        );
    }

    private static DaySplit halfHourDay(List<TariffPeriod> periods) {
        List<Reading> readings = new ArrayList<>();
        readings.add(at(0, 0, "0"));
        for (int i = 1; i <= 48; i++) {
            readings.add(new Reading(DAY.plusMinutes(30L * i), new BigDecimal("0.5").multiply(BigDecimal.valueOf(i))));
        }
        return IntervalEnergyAllocator.split(readings, DAY, MAX_GAP, periods);
    }

    private static BigDecimal sumStartingAtOrAfterHour(DaySplit split, int hour) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Segment s : split.segments()) {
            if (s.start().toLocalDate().equals(DAY.toLocalDate()) && s.start().getHour() >= hour) {
                sum = sum.add(s.kwh());
            }
        }
        return sum;
    }

    @Test
    @DisplayName("跨午夜守恒：平段收口 23:59:59 时不切出 1 秒尾段，全日电量守恒 24 kWh")
    void should_conserve24Kwh_when_flatEndsAt235959() {
        DaySplit split = halfHourDay(dayEndPeriods(LocalTime.of(23, 59, 59)));

        assertTrue(split.complete(), split.rejectReason());
        assertEquals(0, new BigDecimal("24").compareTo(total(split.segments())), "总量必须守恒为 24 kWh");
        assertEquals(0, new BigDecimal("12").compareTo(sumStartingAtOrAfterHour(split, 12)),
                "12:00 之后的平段电量应恰好 12 kWh");
        for (Segment s : split.segments()) {
            assertFalse(s.start().equals(LocalDateTime.of(DAY.toLocalDate(), LocalTime.of(23, 59, 59))),
                    "不得切出起点落在时段之外的 1 秒尾段: " + s);
        }
        Segment last = split.segments().get(split.segments().size() - 1);
        assertEquals(DAY.plusDays(1), last.end(), "最后一段应收到账日窗口右端（午夜）");
    }

    @Test
    @DisplayName("跨午夜守恒：平段收口 LocalTime.MAX（PG 24:00 读回）时全日电量守恒 24 kWh")
    void should_conserve24Kwh_when_flatEndsAtLocalTimeMax() {
        DaySplit split = halfHourDay(dayEndPeriods(LocalTime.MAX));

        assertTrue(split.complete(), split.rejectReason());
        assertEquals(0, new BigDecimal("24").compareTo(total(split.segments())), "总量必须守恒为 24 kWh");
        assertEquals(0, new BigDecimal("12").compareTo(sumStartingAtOrAfterHour(split, 12)));
        for (Segment s : split.segments()) {
            assertFalse(s.start().equals(LocalDateTime.of(DAY.toLocalDate(), LocalTime.MAX)),
                    "不得切出起点落在时段之外的尾段: " + s);
        }
    }
}
