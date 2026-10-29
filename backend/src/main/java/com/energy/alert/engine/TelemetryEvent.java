package com.energy.alert.engine;

import java.math.BigDecimal;

/**
 * 遥测事件（值对象）。
 *
 * @param siteId   站点ID
 * @param deviceId 设备ID
 * @param metric   指标名
 * @param value    指标值
 */
public record TelemetryEvent(Long siteId, Long deviceId, String metric, BigDecimal value) {
}
