package com.energy.dashboard.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.dashboard.service.DashboardQueryService;
import com.energy.dashboard.service.SiteCommissioningRequest;
import com.energy.system.aop.OpLog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 首页/大屏/分析页/充电站看板聚合接口（只读）。
 *
 * <p>登录校验由全局 SaInterceptor 统一处理；siteId 参数在 Service 层过
 * TenantContext.assertSiteVisible 站点守卫。</p>
 */
@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardQueryService dashboardQueryService;
    private final com.energy.dashboard.service.SiteReadinessService siteReadinessService;

    /**
     * 站点就绪度清单：电表/电价方案/分时时段/PCS/逆变器/充电定价/遥测/告警规则/通知渠道
     * 逐项状态与缺口说明——新建站点后不必等到日账单报错才知道缺什么。
     *
     * @param siteId 站点ID
     * @return 就绪度清单
     */
    @GetMapping("/site-readiness")
    public Result<Map<String, Object>> siteReadiness(@RequestParam Long siteId) {
        return Result.success(siteReadinessService.check(siteId));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "站点", action = "投运签认")
    @PostMapping("/site-readiness/signoffs")
    public Result<Map<String, Object>> signOff(@RequestParam Long siteId, @RequestBody SiteCommissioningRequest request) {
        return Result.success(siteReadinessService.signOff(siteId, request));
    }

    /**
     * 近 N 天站点收益排行（大屏）。
     *
     * @param days 天数，默认 7
     * @return [{name, value}]
     */
    @GetMapping("/site-revenue-ranking")
    public Result<List<Map<String, Object>>> siteRevenueRanking(@RequestParam(defaultValue = "7") int days) {
        return Result.success(dashboardQueryService.siteRevenueRanking(days));
    }

    /**
     * 指定年份逐月收益合计（月收益走势）。
     *
     * @param year 年份，默认当年
     * @return [{month, value}]
     */
    @GetMapping("/revenue-monthly")
    public Result<List<Map<String, Object>>> revenueMonthly(@RequestParam(required = false) Integer year) {
        return Result.success(dashboardQueryService.revenueMonthly(
                year == null ? java.time.LocalDate.now().getYear() : year));
    }

    /**
     * 近 N 天各站点用电量排名（分析页）。
     *
     * @param days 天数，默认 7
     * @return [{name, value}]
     */
    @GetMapping("/energy-ranking")
    public Result<List<Map<String, Object>>> energyRanking(@RequestParam(defaultValue = "7") int days) {
        return Result.success(dashboardQueryService.energyRanking(days));
    }

    /**
     * 充电站总览（今日营收/充电量/桩利用率/储能 SOC/充电功率曲线/收入构成）。
     *
     * <p>storageSoc 在储能设备离线/读数过旧时为 null 并带 storageSocStale=true；
     * chargerUtilPct = 有充电功率的桩小时 / (桩数 × 24)。</p>
     *
     * @return 总览数据
     */
    @GetMapping("/evcs-overview")
    public Result<Map<String, Object>> evcsOverview() {
        return Result.success(dashboardQueryService.evcsOverview());
    }

    /**
     * 充电营收（明细行 + 图表序列）。
     *
     * <p>dayValues 为最近数据日逐时充电功率（单位 kW，见 dayUnit），非金额；
     * dataDate/stale 标记数据窗口是否回退到历史水位。</p>
     *
     * @param mode day=近 7 天；month=当月
     * @return {list, dayLabels, dayValues, dayUnit, dayDesc, monthLabels, monthValues, dataDate, stale}
     */
    @GetMapping("/evcs-revenue")
    public Result<Map<String, Object>> evcsRevenue(@RequestParam(defaultValue = "day") String mode) {
        return Result.success(dashboardQueryService.evcsRevenue(mode));
    }

    /**
     * 储能页：SOC 与当日充放电计划（由生效费率方案峰平谷时段推导）。
     *
     * @param siteId 站点ID，可选
     * @return {soc, plan}
     */
    @GetMapping("/evcs-storage")
    public Result<Map<String, Object>> evcsStorage(@RequestParam(required = false) Long siteId) {
        return Result.success(dashboardQueryService.evcsStorage(siteId));
    }

    /**
     * 充电桩列表（含最新充电功率与状态，桩监控页）。
     *
     * @return [{id, name, status, powerKw}]；status=charging/idle/offline，
     *         设备离线或读数过旧时 status=offline 且 powerKw=null
     */
    @GetMapping("/chargers")
    public Result<List<Map<String, Object>>> chargers() {
        return Result.success(dashboardQueryService.chargerList());
    }
}
