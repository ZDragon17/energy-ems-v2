package com.energy.dashboard.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 首页与运营分析大屏查询服务：概览四指标、24h 功率曲线、峰平谷电量构成与站点排行。
 */
@Service
@RequiredArgsConstructor
public class OverviewDashboardQueryService {

    private final JdbcTemplate jdbcTemplate;
    private final DashboardTelemetrySupport support;
    private final StringRedisTemplate stringRedisTemplate;

    /** 首页概览四指标。 */
    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        Double transformerLoad = transformerLoadPct();
        Double soc = support.latestSoc(null);
        result.put("todayRevenue", DashboardTelemetrySupport.round2(latestRevenueSum("total")));
        result.put("transformerLoadPct", transformerLoad == null ? null : DashboardTelemetrySupport.round2(transformerLoad));
        result.put("transformerStale", transformerLoad == null);
        result.put("soc", soc == null ? null : DashboardTelemetrySupport.round2(soc));
        result.put("socStale", soc == null);
        result.put("todayChargeKwh", DashboardTelemetrySupport.round2(support.latestDayChargeKwh(null)));
        result.put("dataDate", latestBillDate());
        return result;
    }

    /** 近 24 小时滚动窗口功率曲线（负荷 / 光伏 / 电网）。 */
    public Map<String, Object> powerCurve() {
        DashboardTelemetrySupport.Window window = support.trailingWindow("meter", "activePower");
        double[] load = support.hourlyAvg("activePower", support.snsByCategory("meter", null),
                window.start(), window.end());
        double[] pv = support.hourlyAvg("pvPower", support.snsByCategory("inverter", null),
                window.start(), window.end());
        double[] charge = support.hourlySum("chargeKwh", support.snsByCategory("pcs", null),
                window.start(), window.end());
        double[] discharge = support.hourlySum("dischargeKwh", support.snsByCategory("pcs", null),
                window.start(), window.end());

        List<String> hours = new ArrayList<>(24);
        List<Double> loadList = new ArrayList<>(24);
        List<Double> pvList = new ArrayList<>(24);
        List<Double> gridList = new ArrayList<>(24);
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("HH:mm");
        for (int i = 0; i < 24; i++) {
            hours.add(window.start().plusHours(i).format(fmt));
            loadList.add(DashboardTelemetrySupport.round2(load[i]));
            pvList.add(DashboardTelemetrySupport.round2(pv[i]));
            gridList.add(DashboardTelemetrySupport.round2(load[i] + charge[i] - pv[i] - discharge[i]));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hours", hours);
        result.put("load", loadList);
        result.put("pv", pvList);
        result.put("grid", gridList);
        result.put("dataDate", window.end().toLocalDate().toString());
        result.put("stale", window.stale());
        return result;
    }

    /** 最近一个有电量的账单日全站峰平谷电量。 */
    public List<Map<String, Object>> energyComposition() {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> params = new ArrayList<>();
        String subVis = vis.appendAndCollect(params);
        String outerVis = vis.appendAndCollect(params);
        String sql = "SELECT COALESCE(SUM(peak_kwh), 0) AS peak, COALESCE(SUM(flat_kwh), 0) AS flat, "
                + "COALESCE(SUM(valley_kwh), 0) AS valley FROM bill_daily "
                + "WHERE status = 'active' AND bill_date = (SELECT MAX(bill_date) FROM bill_daily WHERE status = 'active' "
                + "AND COALESCE(peak_kwh,0)+COALESCE(flat_kwh,0)+COALESCE(valley_kwh,0) > 0" + subVis + ")" + outerVis;
        Map<String, Object> row = jdbcTemplate.queryForMap(sql, params.toArray());
        return Arrays.asList(
                Map.of("name", "峰段", "value", DashboardTelemetrySupport.round2(((Number) row.get("peak")).doubleValue())),
                Map.of("name", "平段", "value", DashboardTelemetrySupport.round2(((Number) row.get("flat")).doubleValue())),
                Map.of("name", "谷段", "value", DashboardTelemetrySupport.round2(((Number) row.get("valley")).doubleValue())));
    }

    /** 近 N 天站点收益排行（revenue_daily 按站点合计）。 */
    public List<Map<String, Object>> siteRevenueRanking(int days) {
        int clampedDays = clampDays(days);
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> params = new ArrayList<>();
        params.add(LocalDate.now().minusDays(clampedDays));
        String visClause = vis.appendAndCollect(params);
        String sql = "SELECT s.name AS name, round(x.v, 2) AS value FROM "
                + "(SELECT site_id, SUM(total) AS v FROM revenue_daily "
                + "WHERE revenue_date >= ?" + visClause + " GROUP BY site_id) x "
                + "JOIN site s ON s.id = x.site_id ORDER BY x.v DESC";
        return jdbcTemplate.queryForList(sql, params.toArray());
    }

    /** 指定年份逐月收益合计（revenue_daily，供月收益走势）。 */
    public List<Map<String, Object>> revenueMonthly(int year) {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> params = new ArrayList<>(List.of(LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1)));
        String visClause = vis.appendAndCollect(params);
        String sql = "SELECT extract(month from revenue_date)::int AS month, SUM(total) AS value "
                + "FROM revenue_daily WHERE revenue_date >= ? AND revenue_date < ?"
                + visClause + " GROUP BY 1 ORDER BY 1";
        return jdbcTemplate.queryForList(sql, params.toArray());
    }

    /** 近 N 天各站点用电量排名（关口电表累计读数差分）。 */
    public List<Map<String, Object>> energyRanking(int days) {
        int clampedDays = clampDays(days);
        List<String> meterSns = support.snsByCategory("meter", null);
        if (meterSns.isEmpty()) {
            return List.of();
        }
        String placeholders = support.placeholders(meterSns.size());
        List<Object> params = new ArrayList<>(meterSns);
        params.add(LocalDate.now().minusDays(clampedDays).atStartOfDay());
        params.add(LocalDate.now().plusDays(1).atStartOfDay());
        return jdbcTemplate.queryForList(
                "SELECT s.name AS name, round(GREATEST(SUM(x.v), 0), 2) AS value FROM "
                        + "(SELECT device_sn, GREATEST(MAX(value) - MIN(value), 0) AS v FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'importKwh' "
                        + "AND time >= ? AND time < ? GROUP BY device_sn) x "
                        + "JOIN device_instance d ON d.sn = x.device_sn AND d.deleted = 0 "
                        + "JOIN site s ON s.id = d.site_id "
                        + "GROUP BY s.id, s.name ORDER BY value DESC",
                params.toArray());
    }

    private String latestBillDate() {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> params = new ArrayList<>();
        String visClause = vis.appendAndCollect(params);
        String sql = "SELECT MAX(revenue_date) FROM revenue_daily WHERE 1 = 1" + visClause;
        java.sql.Date d = jdbcTemplate.queryForObject(sql, java.sql.Date.class, params.toArray());
        return d == null ? null : d.toLocalDate().toString();
    }

    private double latestRevenueSum(String column) {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> params = new ArrayList<>();
        String subVis = vis.appendAndCollect(params);
        String outerVis = vis.appendAndCollect(params);
        String sql = "SELECT COALESCE(SUM(" + column + "), 0) FROM revenue_daily "
                + "WHERE revenue_date = (SELECT MAX(revenue_date) FROM revenue_daily WHERE 1 = 1" + subVis + ")"
                + outerVis;
        Double v = jdbcTemplate.queryForObject(sql, Double.class, params.toArray());
        return v == null ? 0 : v;
    }

    private Double transformerLoadPct() {
        List<String> meterSns = support.snsByCategory("meter", null);
        if (meterSns.isEmpty()) {
            return null;
        }
        Map<Long, Double> powerBySite = new LinkedHashMap<>();
        try {
            Map<String, Double> powerBySn = new LinkedHashMap<>();
            for (String sn : meterSns) {
                Object v = stringRedisTemplate.opsForHash().get(
                        DashboardTelemetrySupport.STATE_KEY_PREFIX + sn, "activePower");
                if (v != null) {
                    powerBySn.put(sn, Double.parseDouble(v.toString()));
                }
            }
            if (!powerBySn.isEmpty()) {
                String snPlaceholders = support.placeholders(powerBySn.size());
                Object[] snParams = powerBySn.keySet().toArray();
                for (Map<String, Object> row : jdbcTemplate.queryForList(
                        "SELECT sn, site_id FROM device_instance WHERE sn IN (" + snPlaceholders + ") AND deleted = 0",
                        snParams)) {
                    String sn = (String) row.get("sn");
                    long siteId = ((Number) row.get("site_id")).longValue();
                    powerBySite.merge(siteId, powerBySn.get(sn), Double::sum);
                }
                Map<Long, Double> kvaBySite = querySiteTransformerKva();
                return averageLoadPct(powerBySite, kvaBySite, true);
            }
        } catch (Exception e) {
            powerBySite.clear();
        }
        String placeholders = support.placeholders(meterSns.size());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (t.device_sn) t.device_sn, d.site_id AS site_id, t.value AS value, "
                        + "t.time AS time "
                        + "FROM device_telemetry t "
                        + "JOIN device_instance d ON d.sn = t.device_sn "
                        + "WHERE t.device_sn IN (" + placeholders + ") AND t.metric = 'activePower' "
                        + "ORDER BY t.device_sn, t.time DESC",
                meterSns.toArray());
        Map<Long, Double> kvaBySite = querySiteTransformerKva();
        for (Map<String, Object> row : rows) {
            if (!support.isFresh(row.get("time"))) {
                continue;
            }
            long siteId = ((Number) row.get("site_id")).longValue();
            powerBySite.merge(siteId, ((Number) row.get("value")).doubleValue(), Double::sum);
        }
        if (powerBySite.isEmpty()) {
            return null;
        }
        return averageLoadPct(powerBySite, kvaBySite, false);
    }

    private Map<Long, Double> querySiteTransformerKva() {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter("id");
        List<Object> params = new ArrayList<>();
        String sql = "SELECT id, transformer_kva FROM site WHERE transformer_kva > 0" + vis.appendAndCollect(params);
        List<Map<String, Object>> rows = params.isEmpty()
                ? jdbcTemplate.queryForList(sql)
                : jdbcTemplate.queryForList(sql, params.toArray());
        Map<Long, Double> kvaBySite = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            kvaBySite.put(((Number) row.get("id")).longValue(),
                    ((Number) row.get("transformer_kva")).doubleValue());
        }
        return kvaBySite;
    }

    private static Double averageLoadPct(Map<Long, Double> powerBySite, Map<Long, Double> kvaBySite, boolean rounded) {
        double sum = 0;
        int n = 0;
        for (Map.Entry<Long, Double> e : powerBySite.entrySet()) {
            Double kva = kvaBySite.get(e.getKey());
            if (kva == null || kva <= 0) {
                continue;
            }
            sum += e.getValue() / kva * 100;
            n++;
        }
        if (n == 0) {
            return null;
        }
        double avg = sum / n;
        return rounded ? DashboardTelemetrySupport.round2(avg) : avg;
    }

    private static int clampDays(int days) {
        if (days < 1) {
            return 7;
        }
        return Math.min(days, 90);
    }
}
