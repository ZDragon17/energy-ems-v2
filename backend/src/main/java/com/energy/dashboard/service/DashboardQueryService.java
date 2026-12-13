package com.energy.dashboard.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 看板聚合查询门面：保持对外契约稳定，内部按职责委托给概览、光储充与公共时序支持组件。
 */
@Service
@RequiredArgsConstructor
public class DashboardQueryService {

    private final DashboardTelemetrySupport telemetrySupport;
    private final OverviewDashboardQueryService overviewService;
    private final EvcsDashboardQueryService evcsService;

    /** 首页概览四指标。 */
    public Map<String, Object> overview() {
        return overviewService.overview();
    }

    /** PCS 最新 SOC 均值；无新鲜读数返回 null。 */
    public Double latestSoc(Long siteId) {
        return telemetrySupport.latestSoc(siteId);
    }

    /** 最近数据日充电桩充电量合计（kWh）。 */
    public double latestDayChargeKwh(Long siteId) {
        return telemetrySupport.latestDayChargeKwh(siteId);
    }

    /** 近 24 小时滚动窗口功率曲线（负荷 / 光伏 / 电网）。 */
    public Map<String, Object> powerCurve() {
        return overviewService.powerCurve();
    }

    /** 站点维度的指标逐小时序列（虚拟点位与报表用）。 */
    public TreeMap<LocalDateTime, BigDecimal> hourlySiteSeries(String metric, Long siteId,
                                                             LocalDateTime start, LocalDateTime end,
                                                             String agg) {
        return telemetrySupport.hourlySiteSeries(metric, siteId, start, end, agg);
    }

    /** 站点维度的指标完整自然日序列（自定义报表用）。 */
    public TreeMap<LocalDate, BigDecimal> dailySiteSeries(String metric, Long siteId,
                                                          LocalDateTime start, LocalDateTime end,
                                                          String agg) {
        return telemetrySupport.dailySiteSeries(metric, siteId, start, end, agg);
    }

    /** 最近一个有电量的账单日全站峰平谷电量。 */
    public List<Map<String, Object>> energyComposition() {
        return overviewService.energyComposition();
    }

    /** 近 N 天站点收益排行（revenue_daily 按站点合计）。 */
    public List<Map<String, Object>> siteRevenueRanking(int days) {
        return overviewService.siteRevenueRanking(days);
    }

    /** 指定年份逐月收益合计（revenue_daily，供月收益走势）。 */
    public List<Map<String, Object>> revenueMonthly(int year) {
        return overviewService.revenueMonthly(year);
    }

    /** 近 N 天各站点用电量排名（关口电表累计读数差分）。 */
    public List<Map<String, Object>> energyRanking(int days) {
        return overviewService.energyRanking(days);
    }

    /** 充电站总览：营收、充电量、桩利用率、储能 SOC、近 24h 充电功率、收入构成。 */
    public Map<String, Object> evcsOverview() {
        return evcsService.evcsOverview();
    }

    /** 充电营收：明细行（近 7 天或本月）+ 图表序列（逐时 / 逐月）。 */
    public Map<String, Object> evcsRevenue(String mode) {
        return evcsService.evcsRevenue(mode);
    }

    /** 充电桩列表（含最新充电功率、当日电量与最后上报分钟数，供桩监控页）。 */
    public List<Map<String, Object>> chargerList() {
        return evcsService.chargerList();
    }

    /** 储能页：SOC + 当日充放电计划。 */
    public Map<String, Object> evcsStorage(Long siteId) {
        return evcsService.evcsStorage(siteId);
    }
}
