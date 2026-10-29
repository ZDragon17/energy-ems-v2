package com.energy.ai.controller;

import com.energy.ai.model.ForecastPoint;
import com.energy.ai.service.DispatchOptimizer;
import com.energy.ai.service.LoadForecaster;
import com.energy.ai.service.PvForecaster;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 预测接口。
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

    private final LoadForecaster loadForecaster;
    private final PvForecaster pvForecaster;
    private final DispatchOptimizer dispatchOptimizer;

    /**
     * 负荷预测（演示：返回 mock 同时刻均值）。
     *
     * @param siteId 站点ID
     * @return 24 点负荷预测
     */
    @GetMapping("/load-forecast")
    public Result<List<ForecastPoint>> loadForecast(@RequestParam Long siteId) {
        Map<Integer, BigDecimal> mockHistory = new HashMap<>();
        for (int h = 0; h < 24; h++) {
            double base = (h >= 9 && h <= 18) ? 800.0 : 350.0;
            mockHistory.put(h, BigDecimal.valueOf(base));
        }
        return Result.success(loadForecaster.forecast(mockHistory));
    }

    /**
     * 光伏出力预测。
     *
     * @param siteId     站点ID
     * @param capacityKw 装机容量 kW
     * @return 24 点光伏功率
     */
    @GetMapping("/pv-forecast")
    public Result<List<ForecastPoint>> pvForecast(@RequestParam Long siteId,
                                                  @RequestParam(defaultValue = "500") BigDecimal capacityKw) {
        return Result.success(pvForecaster.forecast(capacityKw, new BigDecimal("0.85")));
    }

    /**
     * 充放电优化建议。
     *
     * @param siteId     站点ID
     * @param batteryKw 储能额定功率 kW
     * @return 推荐计划
     */
    @GetMapping("/dispatch/recommend")
    public Result<DispatchOptimizer.Recommendation> recommend(@RequestParam Long siteId,
                                                              @RequestParam(defaultValue = "125") BigDecimal batteryKw) {
        return Result.success(dispatchOptimizer.recommend(batteryKw));
    }
}
