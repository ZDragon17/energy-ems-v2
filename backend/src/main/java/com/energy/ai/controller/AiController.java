package com.energy.ai.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.ai.llm.InsightService;
import com.energy.ai.model.AccuracyReport;
import com.energy.ai.model.ForecastResult;
import com.energy.ai.service.AiForecastService;
import com.energy.ai.service.DispatchOptimizer;
import com.energy.common.context.TenantContext;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * AI 预测接口。
 *
 * <p>输入全部真实化（V14）：负荷=遥测逐日逐小时同日型加权、光伏=逆变器实发校准/装机容量理论曲线、
 * 储能功率=site.storage_power_kw、充放电时段/价差=tariff 生效方案推导；
 * 未配置/无数据返回明确错误而不是 mock 计划。</p>
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

    private final AiForecastService forecastService;
    private final InsightService insightService;

    /**
     * 次日负荷预测（同日型近期加权，口径见 basis）。
     */
    @GetMapping("/load-forecast")
    public Result<ForecastResult> loadForecast(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(forecastService.loadForecast(siteId, LocalDate.now().plusDays(1)));
    }

    /**
     * 次日光伏预测（历史实发校准；历史不足退回理论曲线，basis=theoretical）。
     */
    @GetMapping("/pv-forecast")
    public Result<ForecastResult> pvForecast(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(forecastService.pvForecast(siteId, LocalDate.now().plusDays(1)));
    }

    /**
     * 预测回测准确率：用昨天之前的数据预测昨天，对比昨天实测（MAPE）。
     */
    @GetMapping("/forecast/accuracy")
    public Result<AccuracyReport> accuracy(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(forecastService.accuracy(siteId, LocalDate.now().minusDays(1)));
    }

    /**
     * 次日充放电优化建议（TOU 推导时段/价差，按净负荷封顶放电避免倒送）。
     */
    @GetMapping("/dispatch/recommend")
    public Result<DispatchOptimizer.Recommendation> recommend(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(forecastService.recommend(siteId, LocalDate.now().plusDays(1)));
    }

    /**
     * AI 运营诊断（大模型基于事实表生成；POST 因每次调用消耗模型额度，非幂等安全读）。
     *
     * <p>多租户收口：触发 LLM 调用有成本面，限 admin/SUPER_ADMIN
     * （前端储能策略页 roles=['admin']，与页面可见性对齐）。</p>
     *
     * @param refresh true 跳过 10 分钟缓存
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/insight")
    public Result<InsightService.Insight> insight(@RequestParam Long siteId,
                                                  @RequestParam(defaultValue = "false") boolean refresh) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(insightService.insight(siteId, refresh));
    }
}
