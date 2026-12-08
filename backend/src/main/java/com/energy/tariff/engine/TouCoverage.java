package com.energy.tariff.engine;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * TOU 时段表的 24 小时覆盖情况（纯计算、无状态，可直测）。
 *
 * <p>时段表没盖满一天的部分，其电量在结算里按 0 计费（少收）。覆盖情况必须在
 * 计费前算准并留痕，否则缺口只会以日志 WARN 的形式出现、对账时才暴露。</p>
 *
 * <p>覆盖秒数按<strong>并集</strong>算（一天里有多少秒至少有一个时段兜住），
 * 不是各时段时长之和：时段重叠时求和会虚高，既掩盖了重叠、也把重叠处的真实缺口
 * 算没了（例：00:00-12:00 与 06:00-18:00 求和 24h，但当天只兜住 18h）。
 * 重叠秒数单独给出，供运维发现「同一区间被多个时段命中」的错配。</p>
 *
 * @param coveredSeconds 当天被至少一个时段覆盖的秒数（并集）
 * @param gapSeconds     距离盖满 24h 还差的秒数；0 表示已盖满
 * @param overlapSeconds 被多个时段重复覆盖的秒数（各时段时长之和减去并集）；0 表示无重叠
 */
public record TouCoverage(long coveredSeconds, long gapSeconds, long overlapSeconds) {

    /** 一天秒数 */
    public static final int SECONDS_PER_DAY = 24 * 60 * 60;

    /**
     * 按给定时段表计算覆盖情况。
     *
     * <p>缺口按并集算（重叠不重复计数），重叠单独统计。</p>
     *
     * @param periods 时段表
     * @return 覆盖情况
     */
    public static TouCoverage of(List<TariffPeriod> periods) {
        List<long[]> intervals = new ArrayList<>();
        long sum = 0;
        for (TariffPeriod period : periods) {
            for (long[] interval : intervalsOf(period)) {
                intervals.add(interval);
                sum += interval[1] - interval[0];
            }
        }
        long union = unionSeconds(intervals);
        return new TouCoverage(union, Math.max(0, SECONDS_PER_DAY - union), Math.max(0, sum - union));
    }

    /**
     * 是否盖满 24 小时（无缺口）。
     *
     * @return true 表示无缺口
     */
    public boolean fullDay() {
        return gapSeconds == 0;
    }

    /**
     * 时段表是否有重叠（同一区间被多个时段命中）。
     *
     * @return true 表示有重叠
     */
    public boolean overlapping() {
        return overlapSeconds > 0;
    }

    /**
     * 时段在一天内覆盖的秒区间（左闭右开）。
     *
     * <p>「到午夜」的时段（{@link TariffPeriod#endsAtDayEnd()}）右端取 86400；
     * 跨天时段拆成尾段 {@code [start, 24:00)} 与头段 {@code [00:00, end)}。</p>
     */
    private static List<long[]> intervalsOf(TariffPeriod period) {
        List<long[]> intervals = new ArrayList<>(2);
        LocalTime start = period.start();
        LocalTime end = period.end();
        if (end.equals(start)) {
            return intervals; // 零长时段不覆盖任何时刻
        }
        if (end.isAfter(start)) {
            long from = start.toSecondOfDay();
            long to = period.endsAtDayEnd() ? SECONDS_PER_DAY : end.toSecondOfDay();
            if (to > from) {
                intervals.add(new long[]{from, to});
            }
            return intervals;
        }
        // 跨天时段：尾段 [start, 24:00) + 头段 [00:00, end)
        intervals.add(new long[]{start.toSecondOfDay(), SECONDS_PER_DAY});
        long headEnd = end.toSecondOfDay();
        if (headEnd > 0) {
            intervals.add(new long[]{0, headEnd});
        }
        return intervals;
    }

    /** 区间并集的总长度（秒） */
    private static long unionSeconds(List<long[]> intervals) {
        if (intervals.isEmpty()) {
            return 0;
        }
        List<long[]> sorted = new ArrayList<>(intervals);
        sorted.sort(Comparator.comparingLong(interval -> interval[0]));
        long total = 0;
        long currentStart = sorted.get(0)[0];
        long currentEnd = sorted.get(0)[1];
        for (int i = 1; i < sorted.size(); i++) {
            long[] interval = sorted.get(i);
            if (interval[0] <= currentEnd) {
                currentEnd = Math.max(currentEnd, interval[1]);
            } else {
                total += currentEnd - currentStart;
                currentStart = interval[0];
                currentEnd = interval[1];
            }
        }
        return total + (currentEnd - currentStart);
    }
}
