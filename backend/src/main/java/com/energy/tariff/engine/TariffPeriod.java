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

    /**
     * 判断某时刻是否落在本时段内。
     *
     * <p>end &gt; start 为同日时段 [start, end)；end &le; start 且非等长为跨天时段
     * （如 22:00-次日06:00），命中条件为 time &ge; start 或 time &lt; end。</p>
     *
     * @param time 时刻
     * @return 是否命中
     */
    public boolean contains(LocalTime time) {
        if (end.isAfter(start)) {
            return !time.isBefore(start) && time.isBefore(end);
        }
        if (end.equals(start)) {
            // 零长时段不含任何时刻
            return false;
        }
        // 跨天时段：尾段（start 之后）或头段（次日 end 之前）
        return !time.isBefore(start) || time.isBefore(end);
    }
}
