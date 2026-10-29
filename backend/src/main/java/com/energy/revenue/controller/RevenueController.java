package com.energy.revenue.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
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
import java.util.Arrays;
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

    /**
     * 计算并写入日收益。
     *
     * @param req 请求
     * @return 日收益
     */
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
     * @return 概览数据
     */
    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        return Result.success(Map.of(
                "todayRevenue", 0.0,
                "transformerLoadPct", 0.0,
                "soc", 0.0,
                "todayChargeKwh", 0.0
        ));
    }

    /**
     * 近24小时功率曲线（负荷、光伏、电网）。
     *
     * @return 功率曲线数据
     */
    @GetMapping("/power-curve")
    public Result<Map<String, Object>> powerCurve() {
        List<String> hours = Arrays.asList(
                "00:00", "01:00", "02:00", "03:00", "04:00", "05:00",
                "06:00", "07:00", "08:00", "09:00", "10:00", "11:00",
                "12:00", "13:00", "14:00", "15:00", "16:00", "17:00",
                "18:00", "19:00", "20:00", "21:00", "22:00", "23:00"
        );
        List<Double> load = Arrays.asList(
                120.0, 110.0, 100.0, 95.0, 98.0, 110.0,
                150.0, 220.0, 280.0, 320.0, 340.0, 360.0,
                350.0, 330.0, 310.0, 300.0, 320.0, 360.0,
                380.0, 340.0, 280.0, 220.0, 180.0, 150.0
        );
        List<Double> pv = Arrays.asList(
                0.0, 0.0, 0.0, 0.0, 0.0, 10.0,
                40.0, 90.0, 150.0, 200.0, 240.0, 260.0,
                270.0, 250.0, 220.0, 180.0, 120.0, 60.0,
                10.0, 0.0, 0.0, 0.0, 0.0, 0.0
        );
        List<Double> grid = Arrays.asList(
                120.0, 110.0, 100.0, 95.0, 98.0, 100.0,
                110.0, 130.0, 130.0, 120.0, 100.0, 100.0,
                80.0, 80.0, 90.0, 120.0, 180.0, 300.0,
                370.0, 340.0, 280.0, 220.0, 180.0, 150.0
        );
        return Result.success(Map.of(
                "hours", hours,
                "load", load,
                "pv", pv,
                "grid", grid
        ));
    }

    /**
     * 峰平谷电量构成。
     *
     * @return 构成数据
     */
    @GetMapping("/energy-composition")
    public Result<List<Map<String, Object>>> energyComposition() {
        return Result.success(Arrays.asList(
                Map.of("name", "峰段", "value", 1200),
                Map.of("name", "平段", "value", 1800),
                Map.of("name", "谷段", "value", 900)
        ));
    }
}
