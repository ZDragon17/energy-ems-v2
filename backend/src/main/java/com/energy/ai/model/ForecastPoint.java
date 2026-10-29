package com.energy.ai.model;

import java.math.BigDecimal;

/**
 * 单点预测结果。
 *
 * @param hour  小时（0-23）
 * @param value 预测值（功率 kW 或电量 kWh）
 */
public record ForecastPoint(int hour, BigDecimal value) {
}
