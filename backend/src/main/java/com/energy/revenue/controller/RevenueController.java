package com.energy.revenue.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.common.support.SiteScopeSupport;
import com.energy.dashboard.service.DashboardQueryService;
import com.energy.revenue.dto.InvestmentResponse;
import com.energy.revenue.dto.RevenueCalculateRequest;
import com.energy.revenue.entity.RevenueDaily;
import com.energy.revenue.service.RevenueService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 收益相关接口。
 */
@RestController
@RequestMapping("/api/revenue")
@RequiredArgsConstructor
public class RevenueController {

    private final RevenueService revenueService;
    private final DashboardQueryService dashboardQueryService;
    private final SiteScopeSupport siteScopeSupport;

    /**
     * 计算并写入日收益。
     *
     * @param req 请求
     * @return 日收益
     */
    @cn.dev33.satoken.annotation.SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = cn.dev33.satoken.annotation.SaMode.OR)
    @PostMapping("/daily/calculate")
    public Result<RevenueDaily> calculate(@RequestBody RevenueCalculateRequest req) {
        return Result.success(revenueService.calculateDaily(req.getSiteId(), req.getDate()));
    }

    /**
     * 分页查询日收益。
     *
     * @param siteId 站点ID
     * @param start  起始日期
     * @param end    结束日期
     * @param page   页码
     * @param size   每页大小
     * @return 分页
     */
    @GetMapping("/daily")
    public Result<Page<RevenueDaily>> page(@RequestParam(required = false) Long siteId,
                                           @RequestParam(required = false) LocalDate start,
                                           @RequestParam(required = false) LocalDate end,
                                           @RequestParam(defaultValue = "1") long page,
                                           @RequestParam(defaultValue = "20") long size) {
        return Result.success(revenueService.page(siteId, start, end, page, size));
    }

    /**
     * 投资回收分析。
     *
     * @param siteId 站点ID
     * @return 分析结果
     */
    @GetMapping("/investment")
    public Result<InvestmentResponse> investment(@RequestParam Long siteId) {
        return Result.success(revenueService.investment(siteId));
    }

    /**
     * 首页概览数据（今日收益、变压器负荷、SOC、充电量）。
     *
     * <p>真实聚合：最近有数据日的 revenue_daily 合计 + 遥测最新读数（见 DashboardQueryService）。</p>
     *
     * @param tenantId 可选租户ID（仅超管下钻：平台概览 → 租户 → 站点）
     * @return 概览数据
     */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam(required = false) Long tenantId) {
        return Result.success(siteScopeSupport.withTenantSiteScope(tenantId, dashboardQueryService::overview));
    }

    /**
     * 近24小时功率曲线（负荷、光伏、电网），取最近完整数据日的遥测逐时聚合。
     *
     * @param tenantId 可选租户ID（仅超管下钻）
     * @return 功率曲线数据
     */
    @GetMapping("/power-curve")
    public Result<Map<String, Object>> powerCurve(@RequestParam(required = false) Long tenantId) {
        return Result.success(siteScopeSupport.withTenantSiteScope(tenantId, dashboardQueryService::powerCurve));
    }

    /**
     * 峰平谷电量构成，取最近账单日 bill_daily 电量合计。
     *
     * @param tenantId 可选租户ID（仅超管下钻）
     * @return 构成数据
     */
    @GetMapping("/energy-composition")
    public Result<List<Map<String, Object>>> energyComposition(@RequestParam(required = false) Long tenantId) {
        return Result.success(siteScopeSupport.withTenantSiteScope(tenantId, dashboardQueryService::energyComposition));
    }
}
