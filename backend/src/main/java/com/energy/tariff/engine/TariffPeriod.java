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
     * @param time 时刻
     * @return 是否命中
     */
    public boolean contains(LocalTime time) {
        if (!time.isBefore(start) && time.isBefore(end)) {
            return true;
        }
        // 跨天时段（如 22:00-次日06:00）目前预置方案未使用，留作扩展
        return false;
    }
}
