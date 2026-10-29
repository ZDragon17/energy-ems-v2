package com.energy.tariff.engine;

import java.time.LocalDateTime;

/**
 * 一个采集区间的电量（值对象）。
 *
 * @param start 区间开始时刻
 * @param kwh   该区间用电量（kWh）
 */
public record IntervalEnergy(LocalDateTime start, double kwh) {
}
