package com.energy.dashboard.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 看板查询公共基础设施：可见站点 SQL 过滤、设备品类查询、读数新鲜度判定与时序聚合。
 */
@Component
@RequiredArgsConstructor
public class DashboardTelemetrySupport {

    /** 读数新鲜窗口：最新读数距今超过该时长视为过旧，不当作当前值（返回 null/stale） */
    static final Duration FRESH_WINDOW = Duration.ofHours(2);

    /** Redis 实时状态 key 前缀（与 DeviceInstanceService.STATE_KEY_PREFIX 一致；读写双源同键） */
    static final String STATE_KEY_PREFIX = "device:state:";

    private final JdbcTemplate jdbcTemplate;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final StringRedisTemplate stringRedisTemplate;

    /** 滚动窗口（含是否回退到历史水位的 stale 标记） */
    record Window(LocalDateTime start, LocalDateTime end, boolean stale) {
    }

    /** 可见站点 SQL 子句与其绑定参数，成对传递避免子查询漏绑。 */
    record SiteFilter(String clause, List<Object> params) {
        String appendAndCollect(List<Object> target) {
            target.addAll(params);
            return clause;
        }
    }

    /**
     * PCS 最新 SOC 均值（只计新鲜读数，全部过旧返回 null）。
     */
    public Double latestSoc(Long siteId) {
        List<String> pcsSns = snsByCategory("pcs", siteId);
        if (pcsSns.isEmpty()) {
            return null;
        }
        double sum = 0;
        int n = 0;
        try {
            for (String sn : pcsSns) {
                Object v = stringRedisTemplate.opsForHash().get(STATE_KEY_PREFIX + sn, "soc");
                if (v != null) {
                    sum += Double.parseDouble(v.toString());
                    n++;
                }
            }
            return n == 0 ? null : sum / n;
        } catch (Exception e) {
            // Redis 不可用回退 DB DISTINCT ON（保留原路径为兜底）
        }
        String placeholders = placeholders(pcsSns.size());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (device_sn) device_sn, value, time "
                        + "FROM device_telemetry WHERE device_sn IN (" + placeholders + ") "
                        + "AND metric = 'soc' ORDER BY device_sn, time DESC",
                pcsSns.toArray());
        for (Map<String, Object> row : rows) {
            if (!isFresh(row.get("time"))) {
                continue;
            }
            sum += ((Number) row.get("value")).doubleValue();
            n++;
        }
        return n == 0 ? null : sum / n;
    }

    /**
     * 最近数据日充电桩充电量合计（chargeKwh 为当日累计，取每桩当日最大值求和）。
     */
    public double latestDayChargeKwh(Long siteId) {
        List<String> sns = snsByCategory("charger", siteId);
        if (sns.isEmpty()) {
            return 0;
        }
        LocalDate day = latestTelemetryDay("chargeKwh", sns);
        String placeholders = placeholders(sns.size());
        List<Object> params = new ArrayList<>(sns);
        params.add(day.atStartOfDay());
        params.add(day.plusDays(1).atStartOfDay());
        Double sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(v), 0) FROM (SELECT device_sn, MAX(value) AS v FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargeKwh' "
                        + "AND time >= ? AND time < ? GROUP BY device_sn) x",
                Double.class, params.toArray());
        return sum == null ? 0 : sum;
    }

    /**
     * 滚动窗口：起点 = 当前整点 - 24 小时，终点 = 当前整点 + 1 小时；无近期数据时回退最近水位并标 stale。
     */
    Window trailingWindow(String anchorCategory, String anchorMetric) {
        LocalDateTime end = LocalDate.now()
                .atTime(LocalTime.now().truncatedTo(ChronoUnit.HOURS))
                .plusHours(1);
        LocalDateTime[] window = new LocalDateTime[] {end.minusHours(24), end};
        List<String> sns = snsByCategory(anchorCategory, null);
        if (sns.isEmpty()) {
            return new Window(window[0], window[1], false);
        }
        List<Object> params = new ArrayList<>(sns);
        params.add(anchorMetric);
        LocalDateTime latest = jdbcTemplate.queryForObject(
                "SELECT max(time) FROM device_telemetry WHERE device_sn IN (" + placeholders(sns.size()) + ")"
                        + " AND metric = ? AND time >= now() - interval '30 days'",
                LocalDateTime.class, params.toArray());
        if (latest != null && latest.truncatedTo(ChronoUnit.HOURS).isBefore(window[0])) {
            LocalDateTime rebased = latest.truncatedTo(ChronoUnit.HOURS).plusHours(1);
            return new Window(rebased.minusHours(24), rebased, true);
        }
        return new Window(window[0], window[1], false);
    }

    double[] hourlyAvg(String metric, List<String> sns, LocalDateTime start, LocalDateTime end) {
        double[] out = new double[24];
        if (sns.isEmpty()) {
            return out;
        }
        for (Map<String, Object> row : hourlyAgg(metric, sns, start, end, "AVG")) {
            out[((Number) row.get("b")).intValue()] += ((Number) row.get("v")).doubleValue();
        }
        return out;
    }

    double[] hourlySum(String metric, List<String> sns, LocalDateTime start, LocalDateTime end) {
        double[] out = new double[24];
        if (sns.isEmpty()) {
            return out;
        }
        for (Map<String, Object> row : hourlyAgg(metric, sns, start, end, "SUM")) {
            out[((Number) row.get("b")).intValue()] += ((Number) row.get("v")).doubleValue();
        }
        return out;
    }

    private List<Map<String, Object>> hourlyAgg(String metric, List<String> sns,
                                                LocalDateTime start, LocalDateTime end, String fn) {
        String placeholders = placeholders(sns.size());
        List<Object> params = new ArrayList<>();
        params.add(start);
        params.addAll(sns);
        params.add(metric);
        params.add(start);
        params.add(end);
        List<Map<String, Object>> rows = new ArrayList<>(jdbcTemplate.queryForList(
                "SELECT (extract(epoch from bucket - ?) / 3600)::int AS b, COALESCE("
                        + ("AVG".equals(fn) ? "avg_value" : "sum_value") + ", 0) AS v "
                        + "FROM hourly_telemetry_agg WHERE device_sn IN (" + placeholders + ") "
                        + "AND metric = ? AND bucket >= ? AND bucket < ?",
                params.toArray()));

        LocalDateTime staleBoundary = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS).minusHours(1);
        if (end.isAfter(staleBoundary)) {
            Map<Integer, Double> fresh = new LinkedHashMap<>();
            for (Map<String, Object> row : rows) {
                int b = ((Number) row.get("b")).intValue();
                double v = ((Number) row.get("v")).doubleValue();
                fresh.merge(b, v, Double::sum);
            }
            for (Map<String, Object> row : recentFromRaw(metric, sns, start, end, staleBoundary, fn)) {
                fresh.put(((Number) row.get("b")).intValue(), ((Number) row.get("v")).doubleValue());
            }
            return fresh.entrySet().stream()
                    .map(e -> Map.<String, Object>of("b", e.getKey(), "v", e.getValue()))
                    .collect(Collectors.toList());
        }
        return rows;
    }

    private List<Map<String, Object>> recentFromRaw(String metric, List<String> sns,
                                                    LocalDateTime start, LocalDateTime end,
                                                    LocalDateTime staleBoundary, String fn) {
        LocalDateTime from = start.isAfter(staleBoundary) ? start : staleBoundary;
        String placeholders = placeholders(sns.size());
        List<Object> params = new ArrayList<>();
        params.add(start);
        params.addAll(sns);
        params.add(metric);
        params.add(from);
        params.add(end);
        return jdbcTemplate.queryForList(
                "SELECT (extract(epoch from date_trunc('hour', time) - ?) / 3600)::int AS b, COALESCE("
                        + ("AVG".equals(fn) ? "avg(value)" : "sum(value)") + ", 0) AS v "
                        + "FROM device_telemetry WHERE device_sn IN (" + placeholders + ") "
                        + "AND metric = ? AND time >= ? AND time < ? GROUP BY 1",
                params.toArray());
    }

    /** 站点维度的指标逐小时序列（虚拟点位公式与报表取数用）。 */
    public TreeMap<LocalDateTime, BigDecimal> hourlySiteSeries(String metric, Long siteId,
                                                             LocalDateTime start, LocalDateTime end,
                                                             String agg) {
        TenantContext.assertSiteVisible(siteId);
        TreeMap<LocalDateTime, BigDecimal> out = new TreeMap<>();
        List<String> sns = snsOfSite(siteId);
        if (sns.isEmpty()) {
            return out;
        }
        String placeholders = placeholders(sns.size());
        List<Object> params = new ArrayList<>();
        params.addAll(sns);
        params.add(metric);
        params.add(start);
        params.add(end);
        String aggCol = aggCol(agg);
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT bucket, " + aggCol + " AS v FROM hourly_telemetry_agg "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = ? AND bucket >= ? AND bucket < ? "
                        + "GROUP BY bucket",
                params.toArray())) {
            putBucket(out, row);
        }
        LocalDateTime staleBoundary = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS).minusHours(1);
        if (end.isAfter(staleBoundary)) {
            LocalDateTime from = start.isAfter(staleBoundary) ? start : staleBoundary;
            List<Object> rawParams = new ArrayList<>();
            rawParams.addAll(sns);
            rawParams.add(metric);
            rawParams.add(from);
            rawParams.add(end);
            String rawFn = rawFn(agg);
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT date_trunc('hour', time) AS bucket, " + rawFn + " AS v "
                            + "FROM device_telemetry WHERE device_sn IN (" + placeholders + ") "
                            + "AND metric = ? AND time >= ? AND time < ? GROUP BY 1",
                    rawParams.toArray())) {
                putBucket(out, row);
            }
        }
        return out;
    }

    /** 站点维度的指标完整自然日序列（自定义报表行取数用）。 */
    public TreeMap<LocalDate, BigDecimal> dailySiteSeries(String metric, Long siteId,
                                                          LocalDateTime start, LocalDateTime end,
                                                          String agg) {
        TenantContext.assertSiteVisible(siteId);
        TreeMap<LocalDate, BigDecimal> out = new TreeMap<>();
        LocalDateTime dayStart = start.toLocalDate().atStartOfDay();
        LocalDateTime dayEnd = end.toLocalDate().atStartOfDay();
        if (!dayEnd.isAfter(dayStart)) {
            return out;
        }
        if ("DELTA".equals(agg)) {
            var maxHourly = hourlySiteSeries(metric, siteId, dayStart, dayEnd, "MAX");
            var minHourly = hourlySiteSeries(metric, siteId, dayStart, dayEnd, "MIN");
            for (LocalDate day = dayStart.toLocalDate(); day.isBefore(dayEnd.toLocalDate()); day = day.plusDays(1)) {
                BigDecimal dayMax = null;
                BigDecimal dayMin = null;
                boolean complete = true;
                for (int h = 0; h < 24; h++) {
                    BigDecimal hi = maxHourly.get(day.atTime(h, 0));
                    BigDecimal lo = minHourly.get(day.atTime(h, 0));
                    if (hi == null || lo == null) {
                        complete = false;
                        break;
                    }
                    dayMax = dayMax == null ? hi : dayMax.max(hi);
                    dayMin = dayMin == null ? lo : dayMin.min(lo);
                }
                out.put(day, complete && dayMax != null && dayMin != null ? dayMax.subtract(dayMin) : null);
            }
            return out;
        }
        var hourly = hourlySiteSeries(metric, siteId, dayStart, dayEnd, agg);
        boolean isMax = "MAX".equals(agg);
        for (LocalDate day = dayStart.toLocalDate(); day.isBefore(dayEnd.toLocalDate()); day = day.plusDays(1)) {
            boolean complete = true;
            BigDecimal total = BigDecimal.ZERO;
            BigDecimal mean = BigDecimal.ZERO;
            BigDecimal max = null;
            int count = 0;
            for (int h = 0; h < 24; h++) {
                BigDecimal v = hourly.get(day.atTime(h, 0));
                if (!isMax && v == null) {
                    complete = false;
                    break;
                }
                if (v == null) {
                    continue;
                }
                if ("SUM".equals(agg)) {
                    total = total.add(v);
                } else if (isMax) {
                    max = max == null ? v : max.max(v);
                } else {
                    mean = mean.add(v);
                    count++;
                }
            }
            if (!complete) {
                out.put(day, null);
            } else if ("SUM".equals(agg)) {
                out.put(day, total);
            } else if (isMax) {
                out.put(day, max);
            } else {
                out.put(day, count == 0 ? null : mean.divide(BigDecimal.valueOf(count), 4, RoundingMode.HALF_UP));
            }
        }
        return out;
    }

    boolean isFresh(Object time) {
        return time instanceof java.sql.Timestamp ts
                && ts.toLocalDateTime().isAfter(LocalDateTime.now().minus(FRESH_WINDOW));
    }

    LocalDate latestTelemetryDay(String metric, List<String> sns) {
        if (sns.isEmpty()) {
            return LocalDate.now();
        }
        java.sql.Date d = jdbcTemplate.queryForObject(
                "SELECT MAX(time)::date FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders(sns.size()) + ") "
                        + "AND metric = ? AND time >= ?",
                java.sql.Date.class,
                concatParams(sns, metric, LocalDate.now().minusDays(14).atStartOfDay()));
        return d == null ? LocalDate.now() : d.toLocalDate();
    }

    List<DeviceInstance> devicesByCategory(String category, Long siteId) {
        List<ProductTemplate> products = productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>().eq(ProductTemplate::getCategory, category));
        if (products.isEmpty()) {
            return List.of();
        }
        LambdaQueryWrapper<DeviceInstance> qw = new LambdaQueryWrapper<DeviceInstance>()
                .in(DeviceInstance::getProductId, products.stream().map(ProductTemplate::getId).toList());
        if (siteId != null) {
            qw.eq(DeviceInstance::getSiteId, siteId);
        }
        Set<Long> visible = TenantContext.getVisibleSiteIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return List.of();
            }
            qw.in(DeviceInstance::getSiteId, visible);
        }
        return deviceInstanceMapper.selectList(qw);
    }

    List<String> snsByCategory(String category, Long siteId) {
        return devicesByCategory(category, siteId).stream().map(DeviceInstance::getSn).toList();
    }

    List<String> snsOfSite(Long siteId) {
        return deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getSiteId, siteId)
                        .eq(DeviceInstance::getDeleted, 0))
                .stream().map(DeviceInstance::getSn).toList();
    }

    SiteFilter visibleSitesFilter() {
        return visibleSitesFilter("site_id");
    }

    SiteFilter visibleSitesFilter(String columnName) {
        Set<Long> visible = TenantContext.getVisibleSiteIds();
        if (visible == null) {
            return new SiteFilter("", List.of());
        }
        if (visible.isEmpty()) {
            return new SiteFilter(" AND 1 = 0", List.of());
        }
        List<Object> params = visible.stream().map(BigDecimal::valueOf).collect(Collectors.toList());
        return new SiteFilter(" AND " + columnName + " IN (" + placeholders(visible.size()) + ")", params);
    }

    String placeholders(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    static Object[] concatParams(List<String> sns, Object... tail) {
        Object[] out = new Object[sns.size() + tail.length];
        for (int i = 0; i < sns.size(); i++) {
            out[i] = sns.get(i);
        }
        System.arraycopy(tail, 0, out, sns.size(), tail.length);
        return out;
    }

    static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static void putBucket(TreeMap<LocalDateTime, BigDecimal> out, Map<String, Object> row) {
        Object v = row.get("v");
        LocalDateTime bucket = toLocalDateTime(row.get("bucket"));
        if (bucket != null) {
            out.put(bucket, v == null ? null : new BigDecimal(v.toString()));
        }
    }

    private static String aggCol(String agg) {
        return switch (agg == null ? "SUM" : agg) {
            case "AVG" -> "AVG(avg_value)";
            case "MAX" -> "MAX(max_value)";
            case "MIN" -> "MIN(min_value)";
            default -> "SUM(sum_value)";
        };
    }

    private static String rawFn(String agg) {
        return switch (agg == null ? "SUM" : agg) {
            case "AVG" -> "AVG(value)";
            case "MAX" -> "MAX(value)";
            case "MIN" -> "MIN(value)";
            default -> "SUM(value)";
        };
    }

    private static LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime dt) {
            return dt;
        }
        return ((java.time.OffsetDateTime) value).toLocalDateTime();
    }
}
