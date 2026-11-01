package com.energy.dashboard.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.service.TariffQueryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 首页/大屏/充电站看板的聚合查询服务（只读，JdbcTemplate 直查）。
 *
 * <p>口径说明（演示种子数据只到昨天 24 点，因此"今日"类指标统一取
 * 「最近一个有数据的自然日」）：</p>
 * <ul>
 *   <li>收益类：revenue_daily / bill_daily 按最近账单日聚合；</li>
 *   <li>功率类：device_telemetry 逐小时均值（电表 activePower、逆变器 pvPower、充电桩 chargingPower）；</li>
 *   <li>充电量：充电桩 chargeKwh 为当日累计值，取最近数据日各桩读数最大值求和；</li>
 *   <li>站点隔离：全局聚合按 TenantContext 可见站点过滤，null（超管）不过滤。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardQueryService {

    private final JdbcTemplate jdbcTemplate;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final TariffTouPeriodMapper tariffTouPeriodMapper;
    private final TariffQueryService tariffQueryService;

    // ==================== 首页概览（/revenue/overview 真实化） ====================

    /**
     * 首页概览四指标。
     */
    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayRevenue", round2(latestRevenueSum("total")));
        result.put("transformerLoadPct", round2(transformerLoadPct()));
        result.put("soc", round2(latestSoc(null)));
        result.put("todayChargeKwh", round2(latestDayChargeKwh(null)));
        return result;
    }

    /**
     * 最近账单日某列合计（revenue_daily），带可见站点过滤。
     *
     * @param column 聚合列（total / charge_fee / service_fee 等）
     * @return 合计金额
     */
    private double latestRevenueSum(String column) {
        String sql = "SELECT COALESCE(SUM(" + column + "), 0) FROM revenue_daily "
                + "WHERE revenue_date = (SELECT MAX(revenue_date) FROM revenue_daily)"
                + visibleSitesClause();
        List<Object> params = new ArrayList<>();
        addVisibleSiteParams(params);
        Double v = jdbcTemplate.queryForObject(sql, Double.class, params.toArray());
        return v == null ? 0 : v;
    }

    /**
     * 变压器负荷率：各站点（最近时刻电表有功功率 / 变压器容量）的平均值。
     */
    private double transformerLoadPct() {
        List<String> meterSns = snsByCategory("meter", null);
        if (meterSns.isEmpty()) {
            return 0;
        }
        String placeholders = placeholders(meterSns.size());
        // 各电表设备「最近时刻」的有功功率读数（DISTINCT ON 防同一时刻多条读数导致重复计功率）
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (t.device_sn) t.device_sn, d.site_id AS site_id, t.value AS value "
                        + "FROM device_telemetry t "
                        + "JOIN device_instance d ON d.sn = t.device_sn "
                        + "WHERE t.device_sn IN (" + placeholders + ") AND t.metric = 'activePower' "
                        + "ORDER BY t.device_sn, t.time DESC",
                meterSns.toArray());
        if (rows.isEmpty()) {
            return 0;
        }
        // 站点容量
        Map<Long, Double> kvaBySite = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT id, transformer_kva FROM site WHERE transformer_kva > 0")) {
            kvaBySite.put(((Number) row.get("id")).longValue(),
                    ((Number) row.get("transformer_kva")).doubleValue());
        }
        // 逐站：站点电表功率合计 / 容量，再对各站取平均
        Map<Long, Double> powerBySite = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            long siteId = ((Number) row.get("site_id")).longValue();
            powerBySite.merge(siteId, ((Number) row.get("value")).doubleValue(), Double::sum);
        }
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
        return n == 0 ? 0 : sum / n;
    }

    /**
     * PCS 最新 SOC 均值。
     *
     * @param siteId 站点过滤，null 全部
     * @return SOC 百分比
     */
    public double latestSoc(Long siteId) {
        List<String> pcsSns = snsByCategory("pcs", siteId);
        if (pcsSns.isEmpty()) {
            return 0;
        }
        String placeholders = placeholders(pcsSns.size());
        // DISTINCT ON：每台 PCS 取最新一条 soc 读数
        Double avg = jdbcTemplate.queryForObject(
                "SELECT COALESCE(AVG(value), 0) FROM (SELECT DISTINCT ON (device_sn) value "
                        + "FROM device_telemetry WHERE device_sn IN (" + placeholders + ") "
                        + "AND metric = 'soc' ORDER BY device_sn, time DESC) t",
                Double.class, pcsSns.toArray());
        return avg == null ? 0 : avg;
    }

    /**
     * 最近数据日充电桩充电量合计（chargeKwh 为当日累计，取每桩当日最大值求和）。
     *
     * @param siteId 站点过滤，null 全部
     * @return kWh
     */
    public double latestDayChargeKwh(Long siteId) {
        List<String> sns = snsByCategory("charger", siteId);
        if (sns.isEmpty()) {
            return 0;
        }
        LocalDate day = latestTelemetryDay("chargeKwh");
        String placeholders = placeholders(sns.size());
        // 参数序：IN(sns...) -> time >= start -> time < end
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

    // ==================== 近 24h 功率曲线（/revenue/power-curve 真实化） ====================

    /**
     * 近 24 小时滚动窗口（整点对齐）曲线：负荷（电表有功）、光伏（pvPower）、
     * 电网（负荷 + 储能充电 - 光伏 - 储能放电，PCS 放电为正）。
     *
     * <p>用滚动窗口而非自然日：实时遥测持续写入，自然日在凌晨只有少量数据，
     * 滚动窗口任何时刻都能借到前一日种子/历史数据，曲线不会大面积空洞。</p>
     */
    public Map<String, Object> powerCurve() {
        LocalDateTime[] window = trailingWindow();
        double[] load = hourlyAvg("activePower", snsByCategory("meter", null), window[0], window[1]);
        double[] pv = hourlyAvg("pvPower", snsByCategory("inverter", null), window[0], window[1]);
        double[] charge = hourlySum("chargeKwh", snsByCategory("pcs", null), window[0], window[1]);
        double[] discharge = hourlySum("dischargeKwh", snsByCategory("pcs", null), window[0], window[1]);

        List<String> hours = new ArrayList<>(24);
        List<Double> loadList = new ArrayList<>(24);
        List<Double> pvList = new ArrayList<>(24);
        List<Double> gridList = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            hours.add(window[0].plusHours(i).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")));
            loadList.add(round2(load[i]));
            pvList.add(round2(pv[i]));
            // 电网 = 负荷 + 充电 - 光伏 - 放电（母线近似平衡，负值表示余电上网）
            gridList.add(round2(load[i] + charge[i] - pv[i] - discharge[i]));
        }
        return Map.of("hours", hours, "load", loadList, "pv", pvList, "grid", gridList);
    }

    /**
     * 滚动窗口：起点 = 当前整点 - 24 小时，终点 = 当前整点 + 1 小时。
     *
     * <p>数据停报兜底：滚动窗内无数据时回退「最近有数据的水位」重建窗口——
     * 演示环境种子遥测停在历史时刻时，曲线类接口（功率/充电/标签）不再大面积
     * 归零。水位锚定 activePower（功率曲线主指标）：全表 max(time) 会被
     * 无主探测帧（如 anonProbe）等散点指标带偏，窗口盖空主力指标的数据段。</p>
     */
    private LocalDateTime[] trailingWindow() {
        LocalDateTime end = LocalDate.now().atTime(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS))
                .plusHours(1);
        LocalDateTime[] window = new LocalDateTime[] {end.minusHours(24), end};
        // 30 天下界防止水位查询退化成全索引扫（与 latestTelemetryDay 的 14 天下界同理）
        LocalDateTime latest = jdbcTemplate.queryForObject(
                "SELECT max(time) FROM device_telemetry WHERE metric = 'activePower'"
                        + " AND time >= now() - interval '30 days'",
                LocalDateTime.class);
        if (latest != null && latest.truncatedTo(java.time.temporal.ChronoUnit.HOURS).isBefore(window[0])) {
            LocalDateTime rebased = latest.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1);
            return new LocalDateTime[] {rebased.minusHours(24), rebased};
        }
        return window;
    }

    /**
     * 某指标在窗口内逐小时均值（桶号 = 距窗口起点的小时数，无数据桶记 0）。
     */
    private double[] hourlyAvg(String metric, List<String> sns, LocalDateTime start, LocalDateTime end) {
        double[] out = new double[24];
        if (sns.isEmpty()) {
            return out;
        }
        for (Map<String, Object> row : hourlyAgg(metric, sns, start, end, "AVG")) {
            out[((Number) row.get("b")).intValue()] = ((Number) row.get("v")).doubleValue();
        }
        return out;
    }

    /**
     * 某指标在窗口内逐小时合计（PCS chargeKwh/dischargeKwh 本身即小时增量）。
     */
    private double[] hourlySum(String metric, List<String> sns, LocalDateTime start, LocalDateTime end) {
        double[] out = new double[24];
        if (sns.isEmpty()) {
            return out;
        }
        for (Map<String, Object> row : hourlyAgg(metric, sns, start, end, "SUM")) {
            out[((Number) row.get("b")).intValue()] = ((Number) row.get("v")).doubleValue();
        }
        return out;
    }

    /**
     * 逐小时聚合公共查询（bucket = 距 start 的小时偏移）。
     *
     * <p>M1.2 起路由到 hourly_telemetry_agg 聚合层（V5：TS 连续聚合 / PG 物化视图同名），
     * 24h 曲线扫描量从原表整窗降到聚合视图数十行；聚合层对「最近 1-2 小时」存在
     * 刷新盲区（TS 连续聚合 end_offset 1 小时 / 兜底物化视图 5 分钟周期），该区间
     * 原表直查覆盖，保证曲线尾部实时性。</p>
     */
    private List<Map<String, Object>> hourlyAgg(String metric, List<String> sns,
                                                LocalDateTime start, LocalDateTime end, String fn) {
        String placeholders = placeholders(sns.size());
        // 参数序与占位符一致：SELECT 里 bucket-?(start) -> IN(sns...) -> bucket>=?(start) -> bucket<?(end)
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

        // 刷新盲区（最近两小时桶）以原表为准覆盖；窗口完全在过去时无需回查
        LocalDateTime staleBoundary = LocalDateTime.now()
                .truncatedTo(java.time.temporal.ChronoUnit.HOURS).minusHours(1);
        if (end.isAfter(staleBoundary)) {
            Map<Integer, Object> fresh = new java.util.LinkedHashMap<>();
            for (Map<String, Object> row : rows) {
                fresh.put(((Number) row.get("b")).intValue(), row.get("v"));
            }
            for (Map<String, Object> row : recentFromRaw(metric, sns, start, end, staleBoundary, fn)) {
                fresh.put(((Number) row.get("b")).intValue(), row.get("v"));
            }
            return fresh.entrySet().stream()
                    .map(e -> Map.<String, Object>of("b", e.getKey(), "v", e.getValue()))
                    .collect(java.util.stream.Collectors.toList());
        }
        return rows;
    }

    /**
     * 刷新盲区桶的原表直查（与 hourly_telemetry_agg 同口径：AVG→avg、SUM→sum）。
     * 覆盖 [max(start, staleBoundary), end)，窗口起点在盲区之内时 start 已足够严。
     */
    private List<Map<String, Object>> recentFromRaw(String metric, List<String> sns,
                                                    LocalDateTime start, LocalDateTime end,
                                                    LocalDateTime staleBoundary, String fn) {
        LocalDateTime from = start.isAfter(staleBoundary) ? start : staleBoundary;
        String placeholders = placeholders(sns.size());
        // 参数序：SELECT 里桶号锚 ?(start) -> IN(sns...) -> metric -> time>=?(from) -> time<?(end)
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

    // ==================== 峰平谷电量构成（/revenue/energy-composition 真实化） ====================

    /**
     * 最近账单日全站峰平谷电量（bill_daily）。
     */
    public List<Map<String, Object>> energyComposition() {
        String sql = "SELECT COALESCE(SUM(peak_kwh), 0) AS peak, COALESCE(SUM(flat_kwh), 0) AS flat, "
                + "COALESCE(SUM(valley_kwh), 0) AS valley FROM bill_daily "
                + "WHERE bill_date = (SELECT MAX(bill_date) FROM bill_daily)" + visibleSitesClause();
        List<Object> params = new ArrayList<>();
        addVisibleSiteParams(params);
        Map<String, Object> row = jdbcTemplate.queryForMap(sql, params.toArray());
        return Arrays.asList(
                Map.of("name", "峰段", "value", round2(((Number) row.get("peak")).doubleValue())),
                Map.of("name", "平段", "value", round2(((Number) row.get("flat")).doubleValue())),
                Map.of("name", "谷段", "value", round2(((Number) row.get("valley")).doubleValue())));
    }

    // ==================== 大屏 / 分析页扩展接口 ====================

    /**
     * 近 N 天站点收益排行（revenue_daily 按站点合计）。
     */
    public List<Map<String, Object>> siteRevenueRanking(int days) {
        if (days < 1) {
            days = 7;
        }
        // 占位符顺序：日期 -> 可见站点（子查询 WHERE 内）
        String sql = "SELECT s.name AS name, round(x.v, 2) AS value FROM "
                + "(SELECT site_id, SUM(total) AS v FROM revenue_daily "
                + "WHERE revenue_date >= ?" + visibleSitesClause() + " GROUP BY site_id) x "
                + "JOIN site s ON s.id = x.site_id ORDER BY x.v DESC";
        List<Object> params = new ArrayList<>();
        params.add(LocalDate.now().minusDays(days));
        addVisibleSiteParams(params);
        return jdbcTemplate.queryForList(sql, params.toArray());
    }

    /**
     * 指定年份逐月收益合计（revenue_daily，供月收益走势）。
     */
    public List<Map<String, Object>> revenueMonthly(int year) {
        // 占位符顺序：起始日期 -> 结束日期 -> 可见站点
        String sql = "SELECT extract(month from revenue_date)::int AS month, SUM(total) AS value "
                + "FROM revenue_daily WHERE revenue_date >= ? AND revenue_date < ?"
                + visibleSitesClause() + " GROUP BY 1 ORDER BY 1";
        List<Object> params = new ArrayList<>(List.of(LocalDate.of(year, 1, 1),
                LocalDate.of(year + 1, 1, 1)));
        addVisibleSiteParams(params);
        return jdbcTemplate.queryForList(sql, params.toArray());
    }

    /**
     * 近 N 天各站点用电量排名（关口电表累计读数差分）。
     */
    public List<Map<String, Object>> energyRanking(int days) {
        if (days < 1) {
            days = 7;
        }
        List<String> meterSns = snsByCategory("meter", null);
        if (meterSns.isEmpty()) {
            return List.of();
        }
        String placeholders = placeholders(meterSns.size());
        // 参数序：IN(sns...) -> time >= start -> time < end
        List<Object> params = new ArrayList<>(meterSns);
        params.add(LocalDate.now().minusDays(days).atStartOfDay());
        params.add(LocalDate.now().plusDays(1).atStartOfDay());
        // 每表窗口内首末累计读数差 = 区间用电量；一站点一关口表，用站点名展示
        return jdbcTemplate.queryForList(
                "SELECT s.name AS name, round(GREATEST(mx - mn, 0), 2) AS value FROM "
                        + "(SELECT device_sn, MAX(value) AS mx, MIN(value) AS mn FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'importKwh' "
                        + "AND time >= ? AND time < ? GROUP BY device_sn) x "
                        + "JOIN device_instance d ON d.sn = x.device_sn AND d.deleted = 0 "
                        + "JOIN site s ON s.id = d.site_id ORDER BY value DESC",
                params.toArray());
    }

    // ==================== 充电站看板（/dashboard/evcs-*） ====================

    /**
     * 充电站总览：营收、充电量、桩利用率、储能 SOC、近 24h 充电功率、收入构成。
     */
    public Map<String, Object> evcsOverview() {
        String feeSql = "SELECT COALESCE(SUM(charge_fee), 0) AS elec, "
                + "COALESCE(SUM(service_fee), 0) AS svc FROM revenue_daily "
                + "WHERE revenue_date = (SELECT MAX(revenue_date) FROM revenue_daily)"
                + visibleSitesClause();
        List<Object> feeParams = new ArrayList<>();
        addVisibleSiteParams(feeParams);
        Map<String, Object> fee = jdbcTemplate.queryForMap(feeSql, feeParams.toArray());
        double elecFee = ((Number) fee.get("elec")).doubleValue();
        double serviceFee = ((Number) fee.get("svc")).doubleValue();

        LocalDate day = latestTelemetryDay("chargingPower");
        double[] power = hourlyAvg("chargingPower", snsByCategory("charger", null),
                day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        List<String> hours = new ArrayList<>(24);
        List<Double> chargePower = new ArrayList<>(24);
        int activeHours = 0;
        for (int h = 0; h < 24; h++) {
            hours.add(String.format("%02d:00", h));
            chargePower.add(round2(power[h]));
            if (power[h] > 0) {
                activeHours++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayRevenue", round2(elecFee + serviceFee));
        result.put("todayChargeKwh", round2(latestDayChargeKwh(null)));
        result.put("chargerUtilPct", round2(activeHours / 24.0 * 100));
        result.put("storageSoc", round2(latestSoc(null)));
        result.put("hours", hours);
        result.put("chargePower", chargePower);
        result.put("items", List.of(
                Map.of("name", "电费", "value", round2(elecFee)),
                Map.of("name", "服务费", "value", round2(serviceFee))));
        return result;
    }

    /**
     * 充电营收：明细行（近 7 天或本月）+ 图表序列（逐时 / 逐月）。
     *
     * @param mode day=近 7 天明细 + 逐时功率；month=当月明细 + 逐月营收
     */
    public Map<String, Object> evcsRevenue(String mode) {
        LocalDate today = LocalDate.now();
        LocalDate start = "month".equals(mode) ? today.withDayOfMonth(1) : today.minusDays(6);
        LocalDate end = today.plusDays(1);

        // 遥测：每日各桩充电量合计（chargeKwh 当日累计 → 每日取每桩最大值再求和）
        List<String> sns = snsByCategory("charger", null);
        Map<LocalDate, Double> kwhByDay = new LinkedHashMap<>();
        if (!sns.isEmpty()) {
            String placeholders = placeholders(sns.size());
            // 参数序：IN(sns...) -> time >= start -> time < end
            List<Object> params = new ArrayList<>(sns);
            params.add(start.atStartOfDay());
            params.add(end.atStartOfDay());
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT d, SUM(v) AS kwh FROM (SELECT time::date AS d, device_sn, "
                            + "MAX(value) AS v FROM device_telemetry WHERE device_sn IN "
                            + "(" + placeholders + ") AND metric = 'chargeKwh' "
                            + "AND time >= ? AND time < ? GROUP BY 1, 2) t "
                            + "GROUP BY d ORDER BY d", params.toArray())) {
                LocalDate d = ((java.sql.Date) row.get("d")).toLocalDate();
                kwhByDay.put(d, ((Number) row.get("kwh")).doubleValue());
            }
        }

        // 收益：每日 charge_fee / service_fee（占位符顺序：起止日期 -> 可见站点）
        String revSql = "SELECT revenue_date, COALESCE(SUM(charge_fee), 0) AS elec, "
                + "COALESCE(SUM(service_fee), 0) AS svc FROM revenue_daily "
                + "WHERE revenue_date >= ? AND revenue_date < ?" + visibleSitesClause()
                + " GROUP BY revenue_date ORDER BY revenue_date";
        List<Object> revParams = new ArrayList<>(List.of(start, end));
        addVisibleSiteParams(revParams);
        Map<LocalDate, Map<String, Object>> revByDay = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(revSql, revParams.toArray())) {
            revByDay.put(((java.sql.Date) row.get("revenue_date")).toLocalDate(), row);
        }

        // 明细行：以收益表日期为准并集遥测日期
        List<Map<String, Object>> list = new ArrayList<>();
        Set<LocalDate> allDays = new java.util.TreeSet<>();
        allDays.addAll(kwhByDay.keySet());
        allDays.addAll(revByDay.keySet());
        for (LocalDate d : allDays) {
            double kwh = kwhByDay.getOrDefault(d, 0.0);
            Map<String, Object> rev = revByDay.get(d);
            double elec = rev == null ? 0 : ((Number) rev.get("elec")).doubleValue();
            double svc = rev == null ? 0 : ((Number) rev.get("svc")).doubleValue();
            list.add(Map.of("date", d.toString(), "kwh", round2(kwh),
                    "elecFee", round2(elec), "serviceFee", round2(svc),
                    "total", round2(elec + svc)));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("list", list);
        // 图表序列：日模式给最近数据日逐时充电功率，月模式给本年逐月充电营收
        result.put("dayLabels", dayLabels());
        result.put("dayValues", dayChargePower());
        result.put("monthLabels", monthLabels());
        result.put("monthValues", monthlyChargeRevenue(today.getYear()));
        return result;
    }

    /**
     * 充电桩列表（含最新充电功率，供桩监控页）。
     */
    public List<Map<String, Object>> chargerList() {
        List<DeviceInstance> chargers = devicesByCategory("charger", null);
        if (chargers.isEmpty()) {
            return List.of();
        }
        List<String> sns = chargers.stream().map(DeviceInstance::getSn).toList();
        String placeholders = placeholders(sns.size());
        Map<String, Double> powerBySn = new LinkedHashMap<>();
        // 每桩取最新一条 chargingPower 读数
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (device_sn) device_sn, value FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargingPower' "
                        + "ORDER BY device_sn, time DESC", sns.toArray())) {
            powerBySn.put((String) row.get("device_sn"), ((Number) row.get("value")).doubleValue());
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (DeviceInstance d : chargers) {
            double power = powerBySn.getOrDefault(d.getSn(), 0.0);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", d.getId());
            item.put("name", d.getName());
            item.put("status", power > 0 ? "charging" : "idle");
            item.put("powerKw", round2(power));
            item.put("soc", 0);
            list.add(item);
        }
        return list;
    }

    /**
     * 储能页：SOC + 当日充放电计划（由生效费率方案的峰平谷时段推导，
     * 功率取最近数据日 PCS 各时段实测均值）。
     *
     * @param siteId 站点ID，null 用默认方案
     */
    public Map<String, Object> evcsStorage(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        // 谷充峰放的逐时实测功率（最近数据日，无数据为 0）
        LocalDate day = latestTelemetryDay("chargeKwh");
        List<String> pcsSns = snsByCategory("pcs", siteId);
        double[] charge = hourlySum("chargeKwh", pcsSns, day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        double[] discharge = hourlySum("dischargeKwh", pcsSns, day.atStartOfDay(), day.plusDays(1).atStartOfDay());

        List<Map<String, Object>> plan = new ArrayList<>();
        var scheme = tariffQueryService.findEffectiveScheme(siteId == null ? 0L : siteId);
        if (scheme != null) {
            List<TariffTouPeriod> periods = tariffTouPeriodMapper.selectList(
                    new LambdaQueryWrapper<TariffTouPeriod>()
                            .eq(TariffTouPeriod::getSchemeId, scheme.getId())
                            .orderByAsc(TariffTouPeriod::getStartTime));
            mergePeriods(plan, periods, charge, discharge);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("soc", round2(latestSoc(siteId)));
        result.put("plan", plan);
        return result;
    }

    /**
     * 合并连续同类型时段（谷充/峰放/平段停），功率取时段内逐时实测均值。
     * 注意：end_time '24:00' 经 JDBC 映射为 LocalTime.MIN，须还原为 24 点。
     */
    private void mergePeriods(List<Map<String, Object>> plan, List<TariffTouPeriod> periods,
                              double[] charge, double[] discharge) {
        int start = -1;
        int end = -1;
        String type = null;
        for (TariffTouPeriod p : periods) {
            int s = p.getStartTime().getHour();
            // '24:00' 经 pgjdbc 读为 23:59:59.999999999（nano 非 0），还原为 24 点
            int e = p.getEndTime().equals(LocalTime.MIN) || p.getEndTime().getNano() != 0
                    ? 24 : p.getEndTime().getHour();
            if (type != null && type.equals(p.getPeriodType()) && s == end) {
                end = e;
                continue;
            }
            appendPlanRow(plan, type, start, end, charge, discharge);
            type = p.getPeriodType();
            start = s;
            end = e;
        }
        appendPlanRow(plan, type, start, end, charge, discharge);
    }

    /**
     * 追加一行计划：谷段充电、峰段放电、平段待机（功率为该时段实测均值）。
     */
    private void appendPlanRow(List<Map<String, Object>> plan, String type,
                               int start, int end, double[] charge, double[] discharge) {
        if (type == null || start < 0) {
            return;
        }
        double chargeKw = "valley".equals(type) ? avgRange(charge, start, end) : 0;
        double dischargeKw = "peak".equals(type) ? avgRange(discharge, start, end) : 0;
        plan.add(Map.of("period", String.format("%02d:00-%02d:00", start, end),
                "chargeKw", round2(chargeKw),
                "dischargeKw", round2(dischargeKw)));
    }

    /**
     * 数组 [from, to) 区间均值。
     */
    private static double avgRange(double[] values, int from, int to) {
        if (to <= from) {
            return 0;
        }
        return Arrays.stream(values, from, Math.min(to, values.length)).average().orElse(0);
    }

    // ==================== 私有辅助 ====================

    /**
     * 最近数据日（不含未来），无数据回退今天。
     *
     * <p>限定近 14 天窗口：无 window 时 MAX(time) 在最大表上全表扫描
     * （索引 (device_sn, metric, time) 的 metric 中间列挡不住无 sn 前缀查询）；
     * 遥测常驻写入，14 天无任何数据视为无数据日。</p>
     */
    private LocalDate latestTelemetryDay(String metric) {
        java.sql.Date d = jdbcTemplate.queryForObject(
                "SELECT MAX(time)::date FROM device_telemetry "
                        + "WHERE metric = ? AND time >= ?",
                java.sql.Date.class,
                metric, LocalDate.now().minusDays(14).atStartOfDay());
        return d == null ? LocalDate.now() : d.toLocalDate();
    }

    /**
     * 最近数据日逐时充电功率（大屏/日模式图序列）。
     */
    private List<Double> dayChargePower() {
        LocalDateTime[] window = trailingWindow();
        double[] power = hourlyAvg("chargingPower", snsByCategory("charger", null), window[0], window[1]);
        List<Double> out = new ArrayList<>(24);
        for (double v : power) {
            out.add(round2(v));
        }
        return out;
    }

    /**
     * "00:00".."23:00" 标签。
     */
    private List<String> dayLabels() {
        LocalDateTime[] window = trailingWindow();
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        List<String> out = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            out.add(window[0].plusHours(i).format(fmt));
        }
        return out;
    }

    /**
     * 本年逐月充电营收（charge_fee + service_fee），带可见站点过滤。
     */
    private List<Double> monthlyChargeRevenue(int year) {
        // 占位符顺序：起始日期 -> 结束日期 -> 可见站点
        String sql = "SELECT extract(month from revenue_date)::int AS month, "
                + "COALESCE(SUM(charge_fee + service_fee), 0) AS value FROM revenue_daily "
                + "WHERE revenue_date >= ? AND revenue_date < ?" + visibleSitesClause()
                + " GROUP BY 1";
        List<Object> params = new ArrayList<>(List.of(LocalDate.of(year, 1, 1),
                LocalDate.of(year + 1, 1, 1)));
        addVisibleSiteParams(params);
        Double[] months = new Double[12];
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql, params.toArray())) {
            months[((Number) row.get("month")).intValue() - 1] =
                    round2(((Number) row.get("value")).doubleValue());
        }
        List<Double> out = new ArrayList<>(12);
        for (int i = 0; i < 12; i++) {
            out.add(months[i] == null ? 0.0 : months[i]);
        }
        return out;
    }

    /**
     * "1月".."12月" 标签。
     */
    private List<String> monthLabels() {
        List<String> out = new ArrayList<>(12);
        for (int i = 1; i <= 12; i++) {
            out.add(i + "月");
        }
        return out;
    }

    /**
     * 按产品分类查设备（V2 物模型 category：meter / pcs / inverter / charger）。
     */
    private List<DeviceInstance> devicesByCategory(String category, Long siteId) {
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
        // 可见站点过滤（P0 越权修复）：siteId 为 null 的全局聚合此前会跨站点取设备，
        // 普通用户经 chargers/evcs-revenue 等端点看到非本站数据；null（超管）不过滤。
        // 空集合（未绑定任何站点）fail-closed 返回空，与 BillDailyService 等服务口径一致
        Set<Long> visible = TenantContext.getVisibleSiteIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return List.of();
            }
            qw.in(DeviceInstance::getSiteId, visible);
        }
        return deviceInstanceMapper.selectList(qw);
    }

    /**
     * 按产品分类查设备 SN 列表。
     */
    private List<String> snsByCategory(String category, Long siteId) {
        return devicesByCategory(category, siteId).stream().map(DeviceInstance::getSn).toList();
    }

    /**
     * 可见站点过滤子句（"" = 超管/未设置，不过滤）。
     * 占位符按调用处拼接顺序出现在已有参数之后，须配合 addVisibleSiteParams 使用。
     *
     * <p>fail-closed：空集合（已设置但未绑定站点）返回恒假子句而非放开过滤，
     * 与 DeviceInstanceService/BillDailyService 的 -1L 兜底同口径——
     * 未绑定站点的账号不应看到任何站点数据。</p>
     */
    private String visibleSitesClause() {
        Set<Long> visible = TenantContext.getVisibleSiteIds();
        if (visible == null) {
            return "";
        }
        if (visible.isEmpty()) {
            return " AND 1 = 0";
        }
        return " AND site_id IN (" + placeholders(visible.size()) + ")";
    }

    /**
     * 把可见站点 ID 按序追加到参数尾部（与 visibleSitesClause 占位符顺序一致）。
     */
    private void addVisibleSiteParams(List<Object> params) {
        Set<Long> visible = TenantContext.getVisibleSiteIds();
        if (visible == null) {
            return;
        }
        visible.stream().map(BigDecimal::valueOf).forEach(params::add);
    }

    /**
     * N 个 "?" 占位符。
     */
    private String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    /**
     * 保留两位小数。
     */
    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
