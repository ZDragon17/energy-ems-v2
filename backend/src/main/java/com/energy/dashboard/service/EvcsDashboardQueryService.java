package com.energy.dashboard.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.device.entity.DeviceInstance;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.service.TariffQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 光储充业务看板查询服务：充电总览、营收趋势、充电桩实时列表与储能计划对比。
 */
@Service
@RequiredArgsConstructor
public class EvcsDashboardQueryService {

    private final JdbcTemplate jdbcTemplate;
    private final DashboardTelemetrySupport support;
    private final TariffTouPeriodMapper tariffTouPeriodMapper;
    private final TariffQueryService tariffQueryService;

    /** 充电站总览：营收、充电量、桩利用率、储能 SOC、近 24h 充电功率、收入构成。 */
    public Map<String, Object> evcsOverview() {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> feeParams = new ArrayList<>();
        String subVis = vis.appendAndCollect(feeParams);
        String outerVis = vis.appendAndCollect(feeParams);
        String feeSql = "SELECT COALESCE(SUM(charge_fee), 0) AS elec, "
                + "COALESCE(SUM(service_fee), 0) AS svc FROM revenue_daily "
                + "WHERE revenue_date = (SELECT MAX(revenue_date) FROM revenue_daily WHERE 1 = 1"
                + subVis + ")" + outerVis;
        Map<String, Object> fee = jdbcTemplate.queryForMap(feeSql, feeParams.toArray());
        double elecFee = ((Number) fee.get("elec")).doubleValue();
        double serviceFee = ((Number) fee.get("svc")).doubleValue();

        List<String> chargerSns = support.snsByCategory("charger", null);
        LocalDate day = support.latestTelemetryDay("chargingPower", chargerSns);
        double[] power = support.hourlyAvg("chargingPower", chargerSns,
                day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        List<String> hours = new ArrayList<>(24);
        List<Double> chargePower = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            hours.add(String.format("%02d:00", h));
            chargePower.add(DashboardTelemetrySupport.round2(power[h]));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("todayRevenue", DashboardTelemetrySupport.round2(elecFee + serviceFee));
        result.put("todayChargeKwh", DashboardTelemetrySupport.round2(support.latestDayChargeKwh(null)));
        result.put("chargerUtilPct", DashboardTelemetrySupport.round2(chargerUtilPct()));
        Double soc = support.latestSoc(null);
        result.put("storageSoc", soc == null ? null : DashboardTelemetrySupport.round2(soc));
        result.put("storageSocStale", soc == null);
        result.put("hours", hours);
        result.put("chargePower", chargePower);
        result.put("items", List.of(
                Map.of("name", "电费", "value", DashboardTelemetrySupport.round2(elecFee)),
                Map.of("name", "服务费", "value", DashboardTelemetrySupport.round2(serviceFee))));
        return result;
    }

    /** 充电营收：明细行（近 7 天或本月）+ 图表序列（逐时 / 逐月）。 */
    public Map<String, Object> evcsRevenue(String mode) {
        LocalDate today = LocalDate.now();
        LocalDate start = "month".equals(mode) ? today.withDayOfMonth(1) : today.minusDays(6);
        LocalDate end = today.plusDays(1);

        List<String> sns = support.snsByCategory("charger", null);
        Map<LocalDate, Double> kwhByDay = new LinkedHashMap<>();
        if (!sns.isEmpty()) {
            String placeholders = support.placeholders(sns.size());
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

        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> revParams = new ArrayList<>(List.of(start, end));
        String revSql = "SELECT revenue_date, COALESCE(SUM(charge_fee), 0) AS elec, "
                + "COALESCE(SUM(service_fee), 0) AS svc FROM revenue_daily "
                + "WHERE revenue_date >= ? AND revenue_date < ?" + vis.appendAndCollect(revParams)
                + " GROUP BY revenue_date ORDER BY revenue_date";
        Map<LocalDate, Map<String, Object>> revByDay = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(revSql, revParams.toArray())) {
            revByDay.put(((java.sql.Date) row.get("revenue_date")).toLocalDate(), row);
        }

        List<Map<String, Object>> list = new ArrayList<>();
        Set<LocalDate> allDays = new TreeSet<>();
        allDays.addAll(kwhByDay.keySet());
        allDays.addAll(revByDay.keySet());
        for (LocalDate d : allDays) {
            double kwh = kwhByDay.getOrDefault(d, 0.0);
            Map<String, Object> rev = revByDay.get(d);
            double elec = rev == null ? 0 : ((Number) rev.get("elec")).doubleValue();
            double svc = rev == null ? 0 : ((Number) rev.get("svc")).doubleValue();
            list.add(Map.of("date", d.toString(), "kwh", DashboardTelemetrySupport.round2(kwh),
                    "elecFee", DashboardTelemetrySupport.round2(elec),
                    "serviceFee", DashboardTelemetrySupport.round2(svc),
                    "total", DashboardTelemetrySupport.round2(elec + svc)));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("list", list);
        DashboardTelemetrySupport.Window window = support.trailingWindow("charger", "chargingPower");
        result.put("dayLabels", dayLabels(window));
        result.put("dayValues", dayChargePower(window));
        result.put("monthLabels", monthLabels());
        result.put("monthValues", monthlyChargeRevenue(today.getYear()));
        result.put("dayUnit", "kW");
        result.put("dayDesc", "最近数据日各桩逐时充电功率合计（kW，功率值非金额）");
        result.put("dataDate", window.end().toLocalDate().toString());
        result.put("stale", window.stale());
        return result;
    }

    /** 充电桩列表（含最新充电功率、当日电量与最后上报分钟数，供桩监控页）。 */
    public List<Map<String, Object>> chargerList() {
        List<DeviceInstance> chargers = support.devicesByCategory("charger", null);
        if (chargers.isEmpty()) {
            return List.of();
        }
        List<String> sns = chargers.stream().map(DeviceInstance::getSn).toList();
        String placeholders = support.placeholders(sns.size());
        Map<String, Map<String, Object>> latestBySn = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (device_sn) device_sn, value, time FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargingPower' "
                        + "AND time >= now() - interval '2 days' "
                        + "ORDER BY device_sn, time DESC", sns.toArray())) {
            latestBySn.put((String) row.get("device_sn"), row);
        }
        LocalDate kwhDay = support.latestTelemetryDay("chargeKwh", sns);
        Map<String, Double> todayKwhBySn = new LinkedHashMap<>();
        List<Object> kwhParams = new ArrayList<>(sns);
        kwhParams.add(kwhDay.atStartOfDay());
        kwhParams.add(kwhDay.plusDays(1).atStartOfDay());
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT device_sn, MAX(value) AS v FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'chargeKwh' "
                        + "AND time >= ? AND time < ? GROUP BY device_sn",
                kwhParams.toArray())) {
            if (row.get("v") instanceof Number n) {
                todayKwhBySn.put((String) row.get("device_sn"), n.doubleValue());
            }
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (DeviceInstance d : chargers) {
            final String sn = d.getSn();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", d.getId());
            item.put("name", d.getName());
            Map<String, Object> latest = latestBySn.get(sn);
            if (latest == null || !support.isFresh(latest.get("time"))) {
                item.put("status", "offline");
                item.put("powerKw", null);
            } else {
                double power = ((Number) latest.get("value")).doubleValue();
                item.put("status", power > 0 ? "charging" : "idle");
                item.put("powerKw", DashboardTelemetrySupport.round2(power));
            }
            item.put("todayKwh", todayKwhBySn.get(sn) == null
                    ? null : DashboardTelemetrySupport.round2(todayKwhBySn.get(sn)));
            item.put("kwhDate", kwhDay.toString());
            if (latest != null && latest.get("time") instanceof java.sql.Timestamp ts) {
                item.put("lastReportMinAgo", Math.max(0, Duration.between(
                        ts.toLocalDateTime(), LocalDateTime.now()).toMinutes()));
            } else {
                item.put("lastReportMinAgo", null);
            }
            list.add(item);
        }
        return list;
    }

    /** 储能页：SOC + 当日充放电计划。 */
    public Map<String, Object> evcsStorage(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        List<String> pcsSns = support.snsByCategory("pcs", siteId);
        LocalDate day = support.latestTelemetryDay("chargeKwh", pcsSns);
        double[] charge = support.hourlySum("chargeKwh", pcsSns, day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        double[] discharge = support.hourlySum("dischargeKwh", pcsSns, day.atStartOfDay(), day.plusDays(1).atStartOfDay());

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
        Double soc = support.latestSoc(siteId);
        result.put("soc", soc == null ? null : DashboardTelemetrySupport.round2(soc));
        result.put("socStale", soc == null);
        result.put("plan", plan);
        return result;
    }

    private double chargerUtilPct() {
        List<String> sns = support.snsByCategory("charger", null);
        if (sns.isEmpty()) {
            return 0;
        }
        LocalDate day = support.latestTelemetryDay("chargingPower", sns);
        List<Object> params = new ArrayList<>(sns);
        params.add(day.atStartOfDay());
        params.add(day.plusDays(1).atStartOfDay());
        Long pileHours = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM (SELECT device_sn, date_trunc('hour', time) AS b "
                        + "FROM device_telemetry WHERE device_sn IN (" + support.placeholders(sns.size()) + ") "
                        + "AND metric = 'chargingPower' AND time >= ? AND time < ? "
                        + "GROUP BY device_sn, b HAVING avg(value) > 0) x",
                Long.class, params.toArray());
        return pileHours == null ? 0 : pileHours / (sns.size() * 24.0) * 100;
    }

    private void mergePeriods(List<Map<String, Object>> plan, List<TariffTouPeriod> periods,
                              double[] charge, double[] discharge) {
        int start = -1;
        int end = -1;
        String type = null;
        for (TariffTouPeriod p : periods) {
            int s = p.getStartTime().getHour();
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

    private void appendPlanRow(List<Map<String, Object>> plan, String type,
                               int start, int end, double[] charge, double[] discharge) {
        if (type == null || start < 0) {
            return;
        }
        double chargeKw = "valley".equals(type) ? avgRange(charge, start, end) : 0;
        double dischargeKw = "peak".equals(type) ? avgRange(discharge, start, end) : 0;
        plan.add(Map.of("period", String.format("%02d:00-%02d:00", start, end),
                "chargeKw", DashboardTelemetrySupport.round2(chargeKw),
                "dischargeKw", DashboardTelemetrySupport.round2(dischargeKw)));
    }

    private static double avgRange(double[] values, int from, int to) {
        if (to <= from) {
            return 0;
        }
        return Arrays.stream(values, from, Math.min(to, values.length)).average().orElse(0);
    }

    private List<Double> dayChargePower(DashboardTelemetrySupport.Window window) {
        double[] power = support.hourlyAvg("chargingPower", support.snsByCategory("charger", null),
                window.start(), window.end());
        List<Double> out = new ArrayList<>(24);
        for (double v : power) {
            out.add(DashboardTelemetrySupport.round2(v));
        }
        return out;
    }

    private List<String> dayLabels(DashboardTelemetrySupport.Window window) {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("HH:mm");
        List<String> out = new ArrayList<>(24);
        for (int i = 0; i < 24; i++) {
            out.add(window.start().plusHours(i).format(fmt));
        }
        return out;
    }

    private List<Double> monthlyChargeRevenue(int year) {
        DashboardTelemetrySupport.SiteFilter vis = support.visibleSitesFilter();
        List<Object> params = new ArrayList<>(List.of(LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1)));
        String sql = "SELECT extract(month from revenue_date)::int AS month, "
                + "COALESCE(SUM(charge_fee + service_fee), 0) AS value FROM revenue_daily "
                + "WHERE revenue_date >= ? AND revenue_date < ?" + vis.appendAndCollect(params)
                + " GROUP BY 1";
        Double[] months = new Double[12];
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql, params.toArray())) {
            months[((Number) row.get("month")).intValue() - 1] =
                    DashboardTelemetrySupport.round2(((Number) row.get("value")).doubleValue());
        }
        List<Double> out = new ArrayList<>(12);
        for (int i = 0; i < 12; i++) {
            out.add(months[i] == null ? 0.0 : months[i]);
        }
        return out;
    }

    private List<String> monthLabels() {
        List<String> out = new ArrayList<>(12);
        for (int i = 1; i <= 12; i++) {
            out.add(i + "月");
        }
        return out;
    }
}
