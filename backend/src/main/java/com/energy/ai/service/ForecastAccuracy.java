package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * MAPE 计算（纯函数）。
 *
 * <p>实测为 0 或缺失的小时跳过：光伏夜间、负荷停机时段实测为 0，计入会除零或把误差放大到无穷。</p>
 */
public final class ForecastAccuracy {

    private ForecastAccuracy() {
    }

    /** 结果：MAPE（%，null=无可比小时）与参与小时数 */
    public record Mape(BigDecimal value, int hours) {
    }

    public static Mape mape(List<ForecastPoint> forecast, Map<Integer, BigDecimal> actual) {
        double sum = 0;
        int n = 0;
        for (ForecastPoint p : forecast) {
            BigDecimal a = actual == null ? null : actual.get(p.hour());
            if (a == null || a.signum() == 0) {
                continue;
            }
            sum += Math.abs(p.value().doubleValue() - a.doubleValue()) / Math.abs(a.doubleValue());
            n++;
        }
        if (n == 0) {
            return new Mape(null, 0);
        }
        return new Mape(BigDecimal.valueOf(sum / n * 100).setScale(2, RoundingMode.HALF_UP), n);
    }
}
