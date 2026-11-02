package com.energy.ai.controller;

import com.energy.ai.model.ForecastPoint;
import com.energy.ai.service.AiForecastQueryService;
import com.energy.ai.service.DispatchOptimizer;
import com.energy.ai.service.LoadForecaster;
import com.energy.ai.service.PvForecaster;
import com.energy.common.context.TenantContext;
import com.energy.common.result.Result;
import com.energy.site.entity.Site;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * AI 预测接口。
 *
 * <p>输入全部真实化（V14）：负荷=近 7 天遥测同小时均值、光伏容量=site.pv_capacity_kw、
 * 储能功率=site.storage_power_kw、充放电时段/价差=tariff 生效方案推导；
 * 未配置/无数据返回明确错误而不是 mock 计划。</p>
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

    private final LoadForecaster loadForecaster;
    private final PvForecaster pvForecaster;
    private final DispatchOptimizer dispatchOptimizer;
    private final AiForecastQueryService forecastQuery;

    /**
     * 负荷预测（近 7 天遥测同小时均值）。
     *
     * @param siteId 站点ID
     * @return 24 点负荷预测
     */
    @GetMapping("/load-forecast")
    public Result<List<ForecastPoint>> loadForecast(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(loadForecaster.forecast(forecastQuery.loadHistoryAvgPerHour(siteId)));
    }

    /**
     * 光伏出力预测（容量取 site.pv_capacity_kw，晴朗系数 energy.ai.pv-sunny-factor 默认 0.85）。
     *
     * @param siteId 站点ID
     * @return 24 点光伏功率
     */
    @GetMapping("/pv-forecast")
    public Result<List<ForecastPoint>> pvForecast(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        Site site = forecastQuery.mustGetSite(siteId);
        return Result.success(pvForecaster.forecast(forecastQuery.pvCapacityKw(site)));
    }

    /**
     * 充放电优化建议（时段/价差由 TOU 方案推导，功率比例可被站点策略覆盖）。
     *
     * @param siteId 站点ID
     * @return 推荐计划
     */
    @GetMapping("/dispatch/recommend")
    public Result<DispatchOptimizer.Recommendation> recommend(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        Site site = forecastQuery.mustGetSite(siteId);
        BigDecimal batteryKw = forecastQuery.storagePowerKw(site);
        int[] pcts = forecastQuery.chargeDischargePct(siteId);
        return Result.success(dispatchOptimizer.recommend(
                batteryKw, pcts[0], pcts[1], forecastQuery.touWindow(siteId)));
    }
}
