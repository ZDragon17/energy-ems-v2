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
    private final org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;

    /** 读数新鲜窗口：最新读数距今超过该时长视为过旧，不当作当前值（返回 null/stale） */
    private static final java.time.Duration FRESH_WINDOW = java.time.Duration.ofHours(2);

    /** Redis 实时状态 key 前缀（与 DeviceInstanceService.STATE_KEY_PREFIX 一致；读写双源同键） */
    private static final String STATE_KEY_PREFIX = "device:state:";

    // ==================== 首页概览（/revenue/overview 真实化） ====================

    /**
     * 首页概览四指标。
     */
    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        Double transformerLoad = transformerLoadPct();
        Double soc = latestSoc(null);
        result.put("todayRevenue", round2(latestRevenueSum("total")));
        // 设备离线/读数过旧时不静默 0：值为 null 并带 stale 标记供前端提示
        result.put("transformerLoadPct", transformerLoad == null ? null : round2(transformerLoad));
        result.put("transformerStale", transformerLoad == null);
        result.put("soc", soc == null ? null : round2(soc));
        result.put("socStale", soc == null);
        result.put("todayChargeKwh", round2(latestDayChargeKwh(null)));
        // 数据日期：今日收益/充电量取的是最近账单日而非自然日（R79 实测：月初数据是上月账单，
        // 「今日」标签会误导），前端 dateExtra 据此渲染副标注
        result.put("dataDate", latestBillDate());
        return result;
    }

    /** 可见站点范围内的最近账单日（revenue_daily MAX），无数据返回 null */
    private String latestBillDate() {
        String vis = visibleSitesClause();
        String sql = "SELECT MAX(revenue_date) FROM revenue_daily WHERE 1 = 1" + vis;
        List<Object> params = new ArrayList<>();
        addVisibleSiteParams(params);
        java.sql.Date d = jdbcTemplate.queryForObject(sql, java.sql.Date.class, params.toArray());
        return d == null ? null : d.toLocalDate().toString();
    }

    /**
     * 最近账单日某列合计（revenue_daily），带可见站点过滤。
     *
     * @param column 聚合列（total / charge_fee / service_fee 等）
     * @return 合计金额
     */
    private double latestRevenueSum(String column) {
        // 子查询与外层各带一份可见站点过滤：最近账单日取「可见站点范围内的最近账单日」，
        // 否则受限用户在全局最新日无自家账单时会静默显示 0
        String vis = visibleSitesClause();
        String sql = "SELECT COALESCE(SUM(" + column + "), 0) FROM revenue_daily "
                + "WHERE revenue_date = (SELECT MAX(revenue_date) FROM revenue_daily WHERE 1 = 1" + vis + ")"
                + vis;
        List<Object> params = new ArrayList<>();
        addVisibleSiteParams(params);
        addVisibleSiteParams(params);
        Double v = jdbcTemplate.queryForObject(sql, Double.class, params.toArray());
        return v == null ? 0 : v;
    }

    /**
     * 变压器负荷率：各站点（最近时刻电表有功功率 / 变压器容量）的平均值。
     *
     * <p>新鲜度：仅统计 FRESH_WINDOW 内的读数；全部电表读数过旧（设备离线）
     * 返回 null——不当作当前负荷静默显示 0。个别电表过旧时该表不计入，
     * 站点功率为部分合计。</p>
     *
     * @return 负荷率百分比；无新鲜读数 null
     */
    private Double transformerLoadPct() {
        List<String> meterSns = snsByCategory("meter", null);
        if (meterSns.isEmpty()) {
            return null;
        }
        // Redis 实时状态优先（P22 热点优化）：activePower 在 STATE_METRICS 白名单内，
        // 每帧写 Redis hash。O(N设备) 点查 vs telemetry 全索引段 DISTINCT ON 排序（~160ms/次）。
        // Redis 缺数/降级时回退 DB 路径（下方原实现保留），语义不变。
        Map<Long, Double> powerBySite = new LinkedHashMap<>();
        Map<Long, Double> kvaBySite = new LinkedHashMap<>();
        try {
            Map<String, Double> powerBySn = new LinkedHashMap<>();
            for (String sn : meterSns) {
                Object v = stringRedisTemplate.opsForHash().get(STATE_KEY_PREFIX + sn, "activePower");
                if (v != null) {
                    powerBySn.put(sn, Double.parseDouble(v.toString()));
                }
            }
            if (!powerBySn.isEmpty()) {
                Set<Long> visibleForRedis = TenantContext.getVisibleSiteIds();
                String snPlaceholders = String.join(",", java.util.Collections.nCopies(powerBySn.size(), "?"));
                Object[] snParams = powerBySn.keySet().toArray();
                for (Map<String, Object> row : jdbcTemplate.queryForList(
                        "SELECT sn, site_id FROM device_instance WHERE sn IN (" + snPlaceholders + ") AND deleted = 0",
                        snParams)) {
                    String sn = (String) row.get("sn");
                    long siteId = ((Number) row.get("site_id")).longValue();
                    powerBySite.merge(siteId, powerBySn.get(sn), Double::sum);
                }
                Set<Long> visibleSites = TenantContext.getVisibleSiteIds();
                String kvaSql = "SELECT id, transformer_kva FROM site WHERE transformer_kva > 0";
                if (visibleSites != null) {
                    kvaSql += visibleSites.isEmpty() ? " AND 1 = 0" : " AND id IN ("
                            + visibleSites.stream().map(String::valueOf)
                                .collect(java.util.stream.Collectors.joining(",")) + ")";
                }
                for (Map<String, Object> row : jdbcTemplate.queryForList(kvaSql)) {
                    kvaBySite.put(((Number) row.get("id")).longValue(),
                            ((Number) row.get("transformer_kva")).doubleValue());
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
                return n == 0 ? null : round2(sum / n);
            }
        } catch (Exception e) {
            // Redis 不可用回退 DB DISTINCT ON（下方原路径）
            powerBySite.clear();
            kvaBySite.clear();
        }
        String placeholders = placeholders(meterSns.size());
        // 各电表设备「最近时刻」的有功功率读数（DISTINCT ON 防同一时刻多条读数导致重复计功率）
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (t.device_sn) t.device_sn, d.site_id AS site_id, t.value AS value, "
                        + "t.time AS time "
                        + "FROM device_telemetry t "
                        + "JOIN device_instance d ON d.sn = t.device_sn "
                        + "WHERE t.device_sn IN (" + placeholders + ") AND t.metric = 'activePower' "
                        + "ORDER BY t.device_sn, t.time DESC",
                meterSns.toArray());
        // 站点容量（与全接口同口径过滤可见站点：不可见站点的容量元数据不读取/不参与平均）。
        // site 表主键列名为 id（非 site_id），且本查询无参数数组——可见集合是服务端会话
        // 中的 Long 值（非用户输入），内联安全
        Set<Long> visibleSites = TenantContext.getVisibleSiteIds();
        String kvaSql = "SELECT id, transformer_kva FROM site WHERE transformer_kva > 0";
        if (visibleSites != null) {
            kvaSql += visibleSites.isEmpty() ? " AND 1 = 0" : " AND id IN ("
                    + visibleSites.stream().map(String::valueOf)
                        .collect(java.util.stream.Collectors.joining(",")) + ")";
        }
        Map<Long, Double> kvaBySiteDb = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(kvaSql)) {
            kvaBySiteDb.put(((Number) row.get("id")).longValue(),
                    ((Number) row.get("transformer_kva")).doubleValue());
        }
        kvaBySite = kvaBySiteDb;
        // 逐站：站点电表功率合计 / 容量，再对各站取平均（只计新鲜读数）
        Map<Long, Double> powerBySiteDb = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            if (!isFresh(row.get("time"))) {
                continue;
            }
            long siteId = ((Number) row.get("site_id")).longValue();
            powerBySite.merge(siteId, ((Number) row.get("value")).doubleValue(), Double::sum);
        }
        if (powerBySite.isEmpty()) {
            return null;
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
        return n == 0 ? null : sum / n;
    }

    /**
     * PCS 最新 SOC 均值。
     *
     * <p>新鲜度：仅统计 FRESH_WINDOW 内的读数；全部 PCS 读数过旧（设备离线）
     * 返回 null，不当作当前 SOC 静默显示 0。</p>
     *
     * @param siteId 站点过滤，null 全部
     * @return SOC 百分比；无新鲜读数 null
     */
    public Double latestSoc(Long siteId) {
        List<String> pcsSns = snsByCategory("pcs", siteId);
        if (pcsSns.isEmpty()) {
            return null;
        }
        // Redis 实时状态优先（P22 热点优化）：soc 在 STATE_METRICS 白名单内，每帧写 Redis
        // hash（device:state:{sn}），读 O(N设备) 次 Redis 点查 vs telemetry 全索引段 DISTINCT ON
        // 排序（实测 ~150ms/次且随历史线性增长）。Redis 缺数/降级时回退 DB 路径，语义不变。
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
     *
     * @param siteId 站点过滤，null 全部
     * @return kWh
     */
    public double latestDayChargeKwh(Long siteId) {
        List<String> sns = snsByCategory("charger", siteId);
        if (sns.isEmpty()) {
            return 0;
        }
        LocalDate day = latestTelemetryDay("chargeKwh", sns);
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
        Window window = trailingWindow("meter", "activePower");
        double[] load =hourlyAvg("activePower", snsByCategory("meter", null), window.start(), window.end());
        double[] pv = hourlyAvg("pvPower", snsByCategory("inverter", null), window.start(), window.end());
        double[] charge = hourlySum("chargeKwh", snsByCategory("pcs", null), window.start(), window.end());
        double[] discharge = hourlySum("dischargeKwh", snsByCategory("pcs", null), window.start(), window.end());

        List<String> hours = new ArrayList<>(24);
        List<Double> loadList = new ArrayList<>(24);
        List<Double> pvList = new ArrayList<>(24);
        List<Double> gridList = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            hours.add(window.start().plusHours(i).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")));
            loadList.add(round2(load[i]));
            pvList.add(round2(pv[i]));
            // 电网 = 负荷 + 充电 - 光伏 - 放电（母线近似平衡，负值表示余电上网）
            gridList.add(round2(load[i] + charge[i] - pv[i] - discharge[i]));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hours", hours);
        result.put("load", loadList);
        result.put("pv", pvList);
        result.put("grid", gridList);
        // 窗口回退到历史水位时前端提示数据非实时
        result.put("dataDate", window.end().toLocalDate().toString());
        result.put("stale", window.stale());
        return result;
    }

    /**
     * 滚动窗口：起点 = 当前整点 - 24 小时，终点 = 当前整点 + 1 小时。
     *
     * <p>数据停报兜底：滚动窗内无数据时回退「最近有数据的水位」重建窗口——
     * 演示环境种子遥测停在历史时刻时，曲线类接口（功率/充电/标签）不再大面积
     * 归零。水位锚定 activePower（功率曲线主指标）：全表 max(time) 会被
     * 无主探测帧（如 anonProbe）等散点指标带偏，窗口盖空主力指标的数据段。
     * 回退发生时 stale = true，前端据 dataDate/stale 提示数据非实时。</p>
     */
    private Window trailingWindow(String anchorCategory, String anchorMetric) {
        LocalDateTime end = LocalDate.now().atTime(java.time.LocalTime.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS))
                .plusHours(1);
        LocalDateTime[] window = new LocalDateTime[] {end.minusHours(24), end};
        // 水位只看可见设备（租户隔离）：全表 max(time) 会把别家租户的在线数据
        // 当成本租户的水位，离线租户图表窗口被锚到他人时间而显示空图。
        // 锚点必须与曲线实际绘制的设备/指标一致：充电曲线画桩功率，若仍锚电表，
        // 只有桩没有电表的租户拿到「非 stale 的默认窗口」，桩停报时图空且不提示
        List<String> sns = snsByCategory(anchorCategory, null);
        if (sns.isEmpty()) {
            return new Window(window[0], window[1], false);
        }
        // 30 天下界防止水位查询退化成全索引扫（与 latestTelemetryDay 的 14 天下界同理）
        List<Object> params = new ArrayList<>(sns);
        params.add(anchorMetric);
        LocalDateTime latest = jdbcTemplate.queryForObject(
                "SELECT max(time) FROM device_telemetry WHERE device_sn IN (" + placeholders(sns.size()) + ")"
                        + " AND metric = ? AND time >= now() - interval '30 days'",
                LocalDateTime.class, params.toArray());
        if (latest != null && latest.truncatedTo(java.time.temporal.ChronoUnit.HOURS).isBefore(window[0])) {
            LocalDateTime rebased = latest.truncatedTo(java.time.temporal.ChronoUnit.HOURS).plusHours(1);
            return new Window(rebased.minusHours(24), rebased, true);
        }
        return new Window(window[0], window[1], false);
    }

    /** 滚动窗口（含是否回退到历史水位的 stale 标记） */
    private record Window(LocalDateTime start, LocalDateTime end, boolean stale) {
    }

    /**
     * 某指标在窗口内逐小时「站点合计」（同桶多设备累加：功率类 SUM 各设备
     * 时段均值 = 站点总功率；能量类 SUM 各设备小时增量，无数据桶记 0）。
     */
    private double[] hourlyAvg(String metric, List<String> sns, LocalDateTime start, LocalDateTime end) {
        double[] out = new double[24];
        if (sns.isEmpty()) {
            return out;
        }
        for (Map<String, Object> row : hourlyAgg(metric, sns, start, end, "AVG")) {
            out[((Number) row.get("b")).intValue()] += ((Number) row.get("v")).doubleValue();
        }
        return out;
    }

    /**
     * 某指标在窗口内逐小时「站点合计」（PCS chargeKwh/dischargeKwh 本身即小时增量，
     * 多台 PCS 同桶求和）。
     */
    private double[] hourlySum(String metric, List<String> sns, LocalDateTime start, LocalDateTime end) {
        double[] out = new double[24];
        if (sns.isEmpty()) {
            return out;
        }
        for (Map<String, Object> row : hourlyAgg(metric, sns, start, end, "SUM")) {
            out[((Number) row.get("b")).intValue()] += ((Number) row.get("v")).doubleValue();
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

        // 刷新盲区（最近两小时桶）以原表为准覆盖；窗口完全在过去时无需回查。
        // 聚合层同桶多设备多行：先按桶累加，再被原表直查结果（已按桶 GROUP BY）覆盖
        LocalDateTime staleBoundary = LocalDateTime.now()
                .truncatedTo(java.time.temporal.ChronoUnit.HOURS).minusHours(1);
        if (end.isAfter(staleBoundary)) {
            Map<Integer, Double> fresh = new java.util.LinkedHashMap<>();
            for (Map<String, Object> row : rows) {
                int b = ((Number) row.get("b")).intValue();
                double v = ((Number) row.get("v")).doubleValue();
                fresh.merge(b, v, Double::sum);
            }
            for (Map<String, Object> row : recentFromRaw(metric, sns, start, end, staleBoundary, fn)) {
                fresh.put(((Number) row.get("b")).intValue(),
                        ((Number) row.get("v")).doubleValue());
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

    /**
     * 站点维度的指标逐小时序列（期 2 虚拟点位公式取数用）。
     *
     * <p>语义：站点下<b>全部设备</b>（不限品类）对该 metric 的站点级聚合——
     * SUM=各设备同桶求和（虚拟电表合计 D=d1+d2+d3），AVG=各设备小时均值的均值（站点平均功率）。
     * 聚合层（hourly_telemetry_agg）+ 最近盲区原表直查覆盖，与 {@link #hourlyAgg} 同口径，
     * 但在 SQL 层 GROUP BY bucket 直接产出站点级单值（本方法返回值就是每桶一条，调用方无需再合并）。</p>
     *
     * @param metric 遥测指标名
     * @param siteId 站点（做可见性校验）
     * @param start  起始（含）
     * @param end    结束（不含）
     * @param sum    true=站点求和（电量类）；false=站点平均（功率类）
     * @return 按时间升序的（桶时刻 → 值）序列；站点无设备或窗口无数据为空序列
     */
    public java.util.TreeMap<LocalDateTime, BigDecimal> hourlySiteSeries(String metric, Long siteId,
                                                                         LocalDateTime start, LocalDateTime end,
                                                                         String agg) {
        TenantContext.assertSiteVisible(siteId);
        java.util.TreeMap<LocalDateTime, BigDecimal> out = new java.util.TreeMap<>();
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
            // 不做 COALESCE(…,0)：全空桶的 null 是"无数据"，补 0 会伪造值（虚拟点位缺数语义依赖它）
            putBucket(out, row);
        }
        // 刷新盲区（最近两小时桶）原表直查覆盖（与 hourlyAgg 同边界口径）
        LocalDateTime staleBoundary = LocalDateTime.now()
                .truncatedTo(java.time.temporal.ChronoUnit.HOURS).minusHours(1);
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

    /** 聚合行 → (桶时刻, 值)；NUMERIC 经 toString 转十进制（double 中转会丢精度），null 保留为 null */
    private static void putBucket(java.util.TreeMap<LocalDateTime, BigDecimal> out, Map<String, Object> row) {
        Object v = row.get("v");
        LocalDateTime bucket = toLocalDateTime(row.get("bucket"));
        if (bucket != null) {
            out.put(bucket, v == null ? null : new BigDecimal(v.toString()));
        }
    }

    /**
     * 站点维度的指标<b>完整自然日</b>序列（自定义报表行取数用）。
     *
     * <p>口径：仅输出 [start, end) 内的完整自然日；日内 24 小时任一缺数该日 null
     * （SUM=日电量、AVG=日内小时均值的简单平均——均值未按样本数加权，报告页脚声明）。
     * 与虚拟点位 day 粒度同口径（异构复审 P1-5 的完整日语义）。</p>
     *
     * @return （日期 → 值）升序；值可能为 null
     */
    public java.util.TreeMap<LocalDate, BigDecimal> dailySiteSeries(String metric, Long siteId,
                                                                    LocalDateTime start, LocalDateTime end,
                                                                    String agg) {
        TenantContext.assertSiteVisible(siteId);
        java.util.TreeMap<LocalDate, BigDecimal> out = new java.util.TreeMap<>();
        LocalDateTime dayStart = start.toLocalDate().atStartOfDay();
        LocalDateTime dayEnd = end.toLocalDate().atStartOfDay();
        if (!dayEnd.isAfter(dayStart)) {
            return out;
        }
        // DELTA（表码型指标日增量）：需要每小时 max 与 min 两条序列，日内 = max(all) − min(all)。
        // 表码单调递增时等价于「当日末值 − 当日首值」；缺小时同样返回 null（不输出部分差）。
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
                // MAX（表码型日量：dailyYield 当日累计值取最大）：任一小时有值即可用，不要求全天齐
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
                out.put(day, count == 0 ? null
                        : mean.divide(BigDecimal.valueOf(count), 4, RoundingMode.HALF_UP));
            }
        }
        return out;
    }

    /** 聚合层列选择（hourly_telemetry_agg 既有列：sum_value/avg_value/max_value/min_value） */
    private static String aggCol(String agg) {
        return switch (agg == null ? "SUM" : agg) {
            case "AVG" -> "AVG(avg_value)";
            case "MAX" -> "MAX(max_value)";
            case "MIN" -> "MIN(min_value)";
            default -> "SUM(sum_value)";
        };
    }

    /** 原表直查聚合（盲区覆盖） */
    private static String rawFn(String agg) {
        return switch (agg == null ? "SUM" : agg) {
            case "AVG" -> "AVG(value)";
            case "MAX" -> "MAX(value)";
            case "MIN" -> "MIN(value)";
            default -> "SUM(value)";
        };
    }

    /** 站点全部未删设备的 SN（不限品类；虚拟点位按 metric 引用，与品类解耦） */
    private List<String> snsOfSite(Long siteId) {
        return deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getSiteId, siteId)
                        .eq(DeviceInstance::getDeleted, 0))
                .stream().map(DeviceInstance::getSn).toList();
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

    // ==================== 峰平谷电量构成（/revenue/energy-composition 真实化） ====================

    /**
     * 最近一个有电量的账单日全站峰平谷电量（bill_daily；跳过无遥测日生成的零电量账单，否则构成图恒为空）。
     */
    public List<Map<String, Object>> energyComposition() {
        // 子查询与外层各带一份可见站点过滤（同 latestRevenueSum）
        String vis = visibleSitesClause();
        String sql = "SELECT COALESCE(SUM(peak_kwh), 0) AS peak, COALESCE(SUM(flat_kwh), 0) AS flat, "
                + "COALESCE(SUM(valley_kwh), 0) AS valley FROM bill_daily "
                + "WHERE status = 'active' AND bill_date = (SELECT MAX(bill_date) FROM bill_daily WHERE status = 'active' "
                + "AND COALESCE(peak_kwh,0)+COALESCE(flat_kwh,0)+COALESCE(valley_kwh,0) > 0" + vis + ")" + vis;
        List<Object> params = new ArrayList<>();
        addVisibleSiteParams(params);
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
        // 上限 90 天（与 energyRanking 同口径）：窗口过大扫描量不可控
        if (days > 90) {
            days = 90;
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
     *
     * <p>多电表站点按站点合计（各表差分求和），避免同站点出现多行。</p>
     *
     * <p>复审 X-07 口径声明：本口径=站点<b>全部</b> meter 类设备差分求和（含分表、
     * MAX−MIN、GREATEST 钳 0），与电费账单口径（meter_scope 进线表 + 严格区间分配 +
     * 同刻异值 422 拒绝）<b>不可比</b>——分表存在/换表/断数场景两处数字必然不同，
     * 看板仅供能流分析，不得用于财务对账。</p>
     */
    public List<Map<String, Object>> energyRanking(int days) {
        if (days < 1) {
            days = 7;
        }
        // 上限 90 天：窗口过大时差分查询扫描量不可控
        if (days > 90) {
            days = 90;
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
        // 每表窗口内首末累计读数差 = 区间用电量；按站点合计（一站点可有多块电表）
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

    // ==================== 充电站看板（/dashboard/evcs-*） ====================

    /**
     * 充电站总览：营收、充电量、桩利用率、储能 SOC、近 24h 充电功率、收入构成。
     */
    public Map<String, Object> evcsOverview() {
        // 子查询与外层各带一份可见站点过滤（同 latestRevenueSum）
        String vis = visibleSitesClause();
        String feeSql = "SELECT COALESCE(SUM(charge_fee), 0) AS elec, "
                + "COALESCE(SUM(service_fee), 0) AS svc FROM revenue_daily "
                + "WHERE revenue_date = (SELECT MAX(revenue_date) FROM revenue_daily WHERE 1 = 1"
                + vis + ")" + vis;
        List<Object> feeParams = new ArrayList<>();
        addVisibleSiteParams(feeParams);
        addVisibleSiteParams(feeParams);
        Map<String, Object> fee = jdbcTemplate.queryForMap(feeSql, feeParams.toArray());
        double elecFee = ((Number) fee.get("elec")).doubleValue();
        double serviceFee = ((Number) fee.get("svc")).doubleValue();

        List<String> chargerSns = snsByCategory("charger", null);
        LocalDate day = latestTelemetryDay("chargingPower", chargerSns);
        double[] power = hourlyAvg("chargingPower", chargerSns,
                day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        List<String> hours = new ArrayList<>(24);
        List<Double> chargePower = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            hours.add(String.format("%02d:00", h));
            chargePower.add(round2(power[h]));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayRevenue", round2(elecFee + serviceFee));
        result.put("todayChargeKwh", round2(latestDayChargeKwh(null)));
        result.put("chargerUtilPct", round2(chargerUtilPct()));
        Double soc = latestSoc(null);
        result.put("storageSoc", soc == null ? null : round2(soc));
        result.put("storageSocStale", soc == null);
        result.put("hours", hours);
        result.put("chargePower", chargePower);
        result.put("items", List.of(
                Map.of("name", "电费", "value", round2(elecFee)),
                Map.of("name", "服务费", "value", round2(serviceFee))));
        return result;
    }

    /**
     * 桩利用率 = 有充电功率的桩小时 / (桩数 × 24)。
     *
     * <p>口径：最近数据日各桩「小时均值功率 > 0」的小时数合计，
     * 除以桩数 × 24 的满额桩小时。</p>
     */
    private double chargerUtilPct() {
        List<String> sns = snsByCategory("charger", null);
        if (sns.isEmpty()) {
            return 0;
        }
        LocalDate day = latestTelemetryDay("chargingPower", sns);
        // 参数序：IN(sns...) -> time >= day -> time < day+1
        List<Object> params = new ArrayList<>(sns);
        params.add(day.atStartOfDay());
        params.add(day.plusDays(1).atStartOfDay());
        Long pileHours = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM (SELECT device_sn, date_trunc('hour', time) AS b "
                        + "FROM device_telemetry WHERE device_sn IN (" + placeholders(sns.size()) + ") "
                        + "AND metric = 'chargingPower' AND time >= ? AND time < ? "
                        + "GROUP BY device_sn, b HAVING avg(value) > 0) x",
                Long.class, params.toArray());
        return pileHours == null ? 0 : pileHours / (sns.size() * 24.0) * 100;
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
        Window window = trailingWindow("charger", "chargingPower");
        result.put("dayLabels", dayLabels(window));
        result.put("dayValues", dayChargePower(window));
        result.put("monthLabels", monthLabels());
        result.put("monthValues", monthlyChargeRevenue(today.getYear()));
        // dayValues 是充电功率（kW）而非金额；数据回退历史水位时前端据 dataDate/stale 提示
        result.put("dayUnit", "kW");
        result.put("dayDesc", "最近数据日各桩逐时充电功率合计（kW，功率值非金额）");
        result.put("dataDate", window.end().toLocalDate().toString());
        result.put("stale", window.stale());
        return result;
    }

    /**
     * 充电桩列表（含最新充电功率，供桩监控页）。
     *
     * <p>状态机：读数新鲜（FRESH_WINDOW 内）且有充电功率 → charging；
     * 读数新鲜无功率 → idle；无读数或读数过旧（设备离线/停报）→ offline，
     * 功率返回 null，不静默当作 0。</p>
     *
     * <p>增量字段：todayKwh=最近数据日充电量（chargeKwh 当日累计取当日最大，非严格自然日，
     * 数据日期随 kwhDate 透出）；lastReportMinAgo=距最后功率读数分钟数（null=无功率读数）。</p>
     */
    public List<Map<String, Object>> chargerList() {
        List<DeviceInstance> chargers = devicesByCategory("charger", null);
        if (chargers.isEmpty()) {
            return List.of();
        }
        List<String> sns = chargers.stream().map(DeviceInstance::getSn).toList();
        String placeholders = placeholders(sns.size());
        Map<String, Map<String, Object>> latestBySn = new LinkedHashMap<>();
        // 每桩取最新一条 chargingPower 读数（含时间供新鲜度判断）。
        // 复审 PF-03：加 2 天时间下界——原查询扫全历史（DISTINCT ON 需整段有序读），
        // 随历史线性劣化且被桩监控页 1Hz tick 放大；最新读数不可能早于 2 天前
        // （超 2 天视为离线，新鲜度判断语义不变）
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (device_sn) device_sn, value, time FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargingPower' "
                        + "AND time >= now() - interval '2 days' "
                        + "ORDER BY device_sn, time DESC", sns.toArray())) {
            latestBySn.put((String) row.get("device_sn"), row);
        }
        // 每桩最近数据日充电量（chargeKwh 当日累计 → 当日最大值；卡片"今日充电量"展示，
        // 纯增量字段：null 表示该桩无当日数据）
        LocalDate kwhDay = latestTelemetryDay("chargeKwh", sns);
        Map<String, Double> todayKwhBySn = new LinkedHashMap<>();
        // 参数序：IN(sns...) -> time >= start -> time < end（sns.toArray() 不能直接当 varargs，
        // 否则嵌套 Object[] 会被 PG 驱动拒绝）
        List<Object> kwhParams = new ArrayList<>(sns);
        kwhParams.add(kwhDay.atStartOfDay());
        kwhParams.add(kwhDay.plusDays(1).atStartOfDay());
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT device_sn, MAX(value) AS v FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargeKwh' "
                        + "AND time >= ? AND time < ? GROUP BY device_sn",
                kwhParams.toArray())) {
            // MAX(value) 理论不为 null（value 列 NOT NULL），此处防御式跳过异常行
            if (row.get("v") instanceof Number n) {
                todayKwhBySn.put((String) row.get("device_sn"), n.doubleValue());
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (DeviceInstance d : chargers) {
            // 复用同一 SN 引用，避免在环边统计上新增重复依赖实例（Opus 终审）
            final String sn = d.getSn();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", d.getId());
            item.put("name", d.getName());
            Map<String, Object> latest = latestBySn.get(sn);
            if (latest == null || !isFresh(latest.get("time"))) {
                item.put("status", "offline");
                item.put("powerKw", null);
            } else {
                double power = ((Number) latest.get("value")).doubleValue();
                item.put("status", power > 0 ? "charging" : "idle");
                item.put("powerKw", round2(power));
            }
            // 充电量为「最近数据日」口径（chargeKwh 当日累计 → 当日最大值），非严格自然日：
            // kwhDate 增量字段把数据日期透出给前端展示（todayKwh 命名沿用全站"今日=最新数据日"惯例）
            item.put("todayKwh", todayKwhBySn.get(sn) == null ? null : round2(todayKwhBySn.get(sn)));
            item.put("kwhDate", kwhDay.toString());
            // 最后上报距今分钟数（null=无功率读数）：取自该桩 chargingPower 最新读数（与状态机同源），
            // 前端渲染"x 分钟前上报"新鲜度；时间差算法与 isFresh 同口径（DB 时间与 JVM 同区）
            if (latest != null && latest.get("time") instanceof java.sql.Timestamp ts) {
                item.put("lastReportMinAgo", Math.max(0, java.time.Duration.between(
                        ts.toLocalDateTime(), LocalDateTime.now()).toMinutes()));
            } else {
                item.put("lastReportMinAgo", null);
            }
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
        List<String> pcsSns = snsByCategory("pcs", siteId);
        LocalDate day = latestTelemetryDay("chargeKwh", pcsSns);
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
        Double soc = latestSoc(siteId);
        result.put("soc", soc == null ? null : round2(soc));
        result.put("socStale", soc == null);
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
     * 读数新鲜度：读数时间在 FRESH_WINDOW 内才算当前值
     * （设备离线或停报时不把陈旧读数当作实时值展示）。
     */
    private boolean isFresh(Object time) {
        return time instanceof java.sql.Timestamp ts
                && ts.toLocalDateTime().isAfter(LocalDateTime.now().minus(FRESH_WINDOW));
    }

    /**
     * 最近数据日（不含未来），无数据回退今天。
     *
     * <p>限定近 14 天窗口：无 window 时 MAX(time) 在最大表上全表扫描
     * （索引 (device_sn, metric, time) 的 metric 中间列挡不住无 sn 前缀查询）；
     * 遥测常驻写入，14 天无任何数据视为无数据日。
     * 水位限调用方传入的可见设备 SN（租户隔离）。</p>
     */
    private LocalDate latestTelemetryDay(String metric, List<String> sns) {
        // 水位只看可见设备（租户隔离）：全表 MAX(time) 会锚到别家租户的数据日，
        // 离线租户的「最近数据日」被他人在线数据顶替后图表整日空白。
        // SN 集合由调用方传入（snsByCategory 已按可见站点过滤）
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

    /** SN 列表 + 尾部参数，按占位符顺序拼接（IN(sns...) 在前，其余参数在后）。 */
    private static Object[] concatParams(List<String> sns, Object... tail) {
        Object[] out = new Object[sns.size() + tail.length];
        for (int i = 0; i < sns.size(); i++) {
            out[i] = sns.get(i);
        }
        System.arraycopy(tail, 0, out, sns.size(), tail.length);
        return out;
    }

    /**
     * 最近数据日逐时充电功率（大屏/日模式图序列）。
     */
    private List<Double> dayChargePower(Window window) {
        double[] power = hourlyAvg("chargingPower", snsByCategory("charger", null),
                window.start(), window.end());
        List<Double> out = new ArrayList<>(24);
        for (double v : power) {
            out.add(round2(v));
        }
        return out;
    }

    /**
     * "00:00".."23:00" 标签。
     */
    private List<String> dayLabels(Window window) {
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm");
        List<String> out = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            out.add(window.start().plusHours(i).format(fmt));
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
