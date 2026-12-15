package com.energy.device.service;

import com.energy.device.dto.DeviceTelemetryHistory;
import com.energy.device.entity.DeviceInstance;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单设备遥测历史（设备详情页曲线）：按指标分组的分桶序列，读 device_telemetry 原始表。
 * 可见性复用 {@link DeviceInstanceService#getById}（租户/站点隔离在同一处判定，越权即 403/404）。
 */
@Component
@RequiredArgsConstructor
public class DeviceTelemetryQueryService {

    /** 最长回看窗口（小时）：更长的区间走报表/虚拟电表，不在设备页拉全量 */
    static final int MAX_HOURS = 72;
    static final int DEFAULT_HOURS = 24;
    static final int MIN_BUCKET_SECONDS = 60;
    static final int MAX_BUCKET_SECONDS = 6 * 3600;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String SQL = """
            SELECT metric,
                   to_timestamp(floor(extract(epoch FROM time) / ?) * ?) AS bucket,
                   avg(value) AS avg_value, min(value) AS min_value, max(value) AS max_value,
                   count(*) AS cnt
            FROM device_telemetry
            WHERE device_sn = ? AND time >= ? AND time < ?
            GROUP BY metric, bucket
            ORDER BY metric, bucket""";

    private final JdbcTemplate jdbcTemplate;
    private final DeviceInstanceService deviceInstanceService;

    /**
     * 查询设备最近 N 小时的分桶遥测。
     *
     * @param deviceId      设备ID
     * @param hours         回看小时数，空/非法按 24，上限 {@link #MAX_HOURS}
     * @param bucketSeconds 分桶宽度，空/非法按窗口自适应（短窗口 5 分钟，24 小时 1 小时，更长 3 小时）
     * @return 按指标分组的序列；窗口内无数据时 series 为空列表
     */
    public DeviceTelemetryHistory query(Long deviceId, Integer hours, Integer bucketSeconds) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        int span = clamp(hours == null || hours <= 0 ? DEFAULT_HOURS : hours, 1, MAX_HOURS);
        int bucket = clamp(bucketSeconds == null || bucketSeconds <= 0 ? defaultBucket(span) : bucketSeconds,
                MIN_BUCKET_SECONDS, MAX_BUCKET_SECONDS);
        LocalDateTime end = LocalDateTime.now();
        LocalDateTime start = end.minusHours(span);

        Map<String, List<DeviceTelemetryHistory.Point>> grouped = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbcTemplate.query(SQL,
                (PreparedStatementSetter) ps -> {
                    ps.setInt(1, bucket);
                    ps.setInt(2, bucket);
                    ps.setString(3, device.getSn());
                    ps.setTimestamp(4, Timestamp.valueOf(start));
                    ps.setTimestamp(5, Timestamp.valueOf(end));
                },
                (RowMapper<Map<String, Object>>) (rs, i) -> toRow(rs));
        for (Map<String, Object> row : rows) {
            grouped.computeIfAbsent((String) row.get("metric"), k -> new ArrayList<>())
                    .add(new DeviceTelemetryHistory.Point(
                            (String) row.get("time"),
                            (BigDecimal) row.get("avg"),
                            (BigDecimal) row.get("min"),
                            (BigDecimal) row.get("max"),
                            (Long) row.get("cnt")));
        }
        List<DeviceTelemetryHistory.MetricSeries> series = grouped.entrySet().stream()
                .map(e -> new DeviceTelemetryHistory.MetricSeries(e.getKey(), e.getValue()))
                .toList();
        return new DeviceTelemetryHistory(deviceId, device.getSn(),
                start.format(TIME), end.format(TIME), bucket, series);
    }

    static int defaultBucket(int spanHours) {
        if (spanHours <= 3) {
            return 300;
        }
        return spanHours <= 24 ? 3600 : 3 * 3600;
    }

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static Map<String, Object> toRow(ResultSet rs) throws SQLException {
        Timestamp bucket = rs.getTimestamp("bucket");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("metric", rs.getString("metric"));
        row.put("time", bucket == null ? null : bucket.toLocalDateTime().format(TIME));
        row.put("avg", rs.getBigDecimal("avg_value"));
        row.put("min", rs.getBigDecimal("min_value"));
        row.put("max", rs.getBigDecimal("max_value"));
        row.put("cnt", rs.getLong("cnt"));
        return row;
    }
}
