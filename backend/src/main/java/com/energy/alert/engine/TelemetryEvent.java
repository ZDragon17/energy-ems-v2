package com.energy.alert.engine;

import java.math.BigDecimal;

/**
 * 遥测事件（值对象）。
 *
 * @param siteId   站点ID
 * @param deviceId 设备ID
 * @param metric   指标名
 * @param value    指标值
 * @param tenantId 设备所属租户（告警链按它隔离规则；异步冲刷线程无请求级 TenantContext）
 */
public record TelemetryEvent(Long siteId, Long deviceId, String metric, BigDecimal value, Long tenantId) {
}
