package com.energy.device.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 单设备遥测历史（设备详情页曲线）：按指标分组的分桶序列。
 * 时间为服务器本地时间字符串（yyyy-MM-dd HH:mm），调用方直接作横轴标签，不再做时区换算。
 *
 * @param deviceId     设备ID
 * @param sn           设备 SN（遥测表按 SN 归属）
 * @param from         窗口起点
 * @param to           窗口终点
 * @param bucketSeconds 分桶宽度（秒）
 * @param series       指标序列（按指标名排序）
 */
public record DeviceTelemetryHistory(
        Long deviceId,
        String sn,
        String from,
        String to,
        int bucketSeconds,
        List<MetricSeries> series) {

    /** 一个指标的序列 */
    public record MetricSeries(String metric, List<Point> points) {
    }

    /** 一个分桶点：均值/最小/最大/样本数 */
    public record Point(String time, BigDecimal avg, BigDecimal min, BigDecimal max, long count) {
    }
}
