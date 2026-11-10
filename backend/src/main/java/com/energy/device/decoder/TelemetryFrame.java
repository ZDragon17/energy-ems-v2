package com.energy.device.decoder;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 协议解码后的一帧遥测数据。
 *
 * @param sn     设备序列号
 * @param metric 指标名
 * @param value  指标值
 * @param ts     采集时间
 */
public record TelemetryFrame(String sn, String metric, BigDecimal value, LocalDateTime ts) {
}
