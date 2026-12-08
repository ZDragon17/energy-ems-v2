package com.energy.tariff.engine;

import java.util.List;

/**
 * TOU 时段表的 24 小时覆盖情况（纯计算、无状态，可直测）。
 *
 * <p>时段表没盖满一天的部分，其电量在结算里按 0 计费（少收）。覆盖情况必须在
 * 计费前算准并留痕，否则缺口只会以日志 WARN 的形式出现、对账时才暴露。</p>
 *
 * @param coveredSeconds 时段表覆盖的秒数（各时段 {@link TariffPeriod#coveredSeconds()} 之和）
 * @param gapSeconds     距离盖满 24h 还差的秒数；0 表示已盖满
 */
public record TouCoverage(long coveredSeconds, long gapSeconds) {

    /** 一天秒数 */
    public static final int SECONDS_PER_DAY = 24 * 60 * 60;

    /**
     * 按给定时段表计算覆盖情况。
     *
     * <p>时段重叠时覆盖秒数之和可能超过一天，缺口按 0 处理（不报负数）。</p>
     *
     * @param periods 时段表
     * @return 覆盖情况
     */
    public static TouCoverage of(List<TariffPeriod> periods) {
        long covered = periods.stream().mapToLong(TariffPeriod::coveredSeconds).sum();
        return new TouCoverage(covered, Math.max(0, SECONDS_PER_DAY - covered));
    }

    /**
     * 是否盖满 24 小时（无缺口）。
     *
     * @return true 表示无缺口
     */
    public boolean fullDay() {
        return gapSeconds == 0;
    }
}
