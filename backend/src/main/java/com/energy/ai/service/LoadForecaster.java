package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 负荷预测：基于历史同时刻加权平均。
 */
@Service
public class LoadForecaster {

    /**
     * 用历史同时刻均值预测 24 点负荷。
     *
     * @param historyAvgPerHour 历史每小时平均负荷（0-23 -> kW）
     * @return 24 点预测
     */
    public List<ForecastPoint> forecast(Map<Integer, BigDecimal> historyAvgPerHour) {
        List<ForecastPoint> points = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            BigDecimal v = historyAvgPerHour.getOrDefault(h, BigDecimal.ZERO);
            points.add(new ForecastPoint(h, v.setScale(2, RoundingMode.HALF_UP)));
        }
        return points;
    }
}
