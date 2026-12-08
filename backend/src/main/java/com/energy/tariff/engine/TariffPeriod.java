package com.energy.tariff.engine;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 分时电价时段（值对象，不可变）。
 *
 * @param periodType 时段类型：peak / flat / valley
 * @param start      起始时刻（含）
 * @param end        结束时刻（不含）
 * @param price      单价（元/kWh）
 */
public record TariffPeriod(String periodType, LocalTime start, LocalTime end, BigDecimal price) {

    /** 一天秒数 */
    private static final int SECONDS_PER_DAY = 24 * 60 * 60;
    /** 平台「到午夜」写法之一：整秒 23:59:59 */
    private static final LocalTime LAST_SECOND = LocalTime.of(23, 59, 59);

    /**
     * 判断某时刻是否落在本时段内。
     *
     * <p>end &gt; start 为同日时段 [start, end)；end &le; start 且非等长为跨天时段
     * （如 22:00-次日06:00），命中条件为 time &ge; start 或 time &lt; end。
     * 「到午夜」的时段（{@link #endsAtDayEnd()}）覆盖到当日最后一刻。</p>
     *
     * @param time 时刻
     * @return 是否命中
     */
    public boolean contains(LocalTime time) {
        if (end.isAfter(start)) {
            if (endsAtDayEnd()) {
                // 午夜收口写法：覆盖 [start, 当日最后一刻]，含 23:59:59 本身
                // 及其后的亚秒时刻（PG 的 24:00 读回为 LocalTime.MAX，也在此列）
                return !time.isBefore(start);
            }
            return !time.isBefore(start) && time.isBefore(end);
        }
        if (end.equals(start)) {
            // 零长时段不含任何时刻
            return false;
        }
        // 跨天时段：尾段（start 之后）或头段（次日 end 之前）
        return !time.isBefore(start) || time.isBefore(end);
    }

    /**
     * 本时段是否覆盖到当日午夜。
     *
     * <p>平台对「时段到 24:00」有三种等价写法：API 强制的 23:59:59
     * （{@code TariffSchemeService} 提示「24:00 请按 23:59:59 收口」）、PostgreSQL
     * {@code time} 列里存的 24:00（pgjdbc 读回为 {@link LocalTime#MAX}
     * = 23:59:59.999999999）、以及跨天时段的 end=00:00。三者统一按「到午夜」理解。</p>
     *
     * <p>不统一理解会出确定性算钱错误：时段末尾会剩下一个起点落在时段之外的小段，
     * 按右开区间匹配永远命中不了，该段电量被按 0 计费（每日少计约 1 秒电量）。</p>
     *
     * <p>「到午夜」只认三种写法里的精确值：整秒 23:59:59、PG {@code time} 列里存的
     * 24:00（pgjdbc 读回为 {@link LocalTime#MAX}）、跨天时段的 end=00:00。
     * 不能用 {@code toSecondOfDay() >= 86399} 判定：它会把 23:59:59.5 也截成
     * 86399，把「差半秒到午夜」误当成「到午夜」，末尾那 1 秒被算成已覆盖。</p>
     *
     * @return 是否覆盖到当日午夜
     */
    public boolean endsAtDayEnd() {
        if (end.equals(start)) {
            return false;
        }
        if (!end.isAfter(start)) {
            // 跨天时段：只有 end=00:00 表示「到午夜」（22:00-06:00 这类不是）
            return end.equals(LocalTime.MIDNIGHT);
        }
        // 同日时段：整秒 23:59:59 与 PG 的 24:00（LocalTime.MAX）都是平台的 24:00 写法
        return end.equals(LAST_SECOND) || end.equals(LocalTime.MAX);
    }

    /**
     * 本时段覆盖的时长（秒）：午夜收口按到当日最后一刻计，跨天时段按跨到次日计。
     *
     * @return 覆盖秒数
     */
    public long coveredSeconds() {
        if (end.equals(start)) {
            return 0;
        }
        if (end.isAfter(start)) {
            if (endsAtDayEnd()) {
                return SECONDS_PER_DAY - start.toSecondOfDay();
            }
            return end.toSecondOfDay() - start.toSecondOfDay();
        }
        // 跨天时段：[start, 次日 end)
        if (end.equals(LocalTime.MIDNIGHT)) {
            return SECONDS_PER_DAY - start.toSecondOfDay();
        }
        return (SECONDS_PER_DAY - start.toSecondOfDay()) + end.toSecondOfDay();
    }
}
