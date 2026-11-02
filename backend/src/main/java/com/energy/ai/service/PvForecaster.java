package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 光伏功率预测：基于装机容量与日照钟形曲线的统计方法。
 */
@Service
public class PvForecaster {

    /** 晴朗系数（0~1）：可配 energy.ai.pv-sunny-factor，默认 0.85 */
    @Value("${energy.ai.pv-sunny-factor:0.85}")
    private BigDecimal sunnyFactor = new BigDecimal("0.85");

    /**
     * 预测次日 24 点光伏出力（容量由调用方从 site.pv_capacity_kw 传入）。
     *
     * @param capacityKw 装机容量 kW
     * @return 24 点功率预测
     */
    public List<ForecastPoint> forecast(BigDecimal capacityKw) {
        return forecast(capacityKw, sunnyFactor);
    }

    /**
     * 预测次日 24 点光伏出力（显式晴朗系数，便于单测与定制）。
     *
     * @param capacityKw 装机容量 kW
     * @param factor 晴朗系数 0~1
     * @return 24 点功率预测
     */
    public List<ForecastPoint> forecast(BigDecimal capacityKw, BigDecimal factor) {
        List<ForecastPoint> points = new ArrayList<>(24);
        BigDecimal f = factor == null ? new BigDecimal("0.85") : factor;
        for (int h = 0; h < 24; h++) {
            double ratio = bellCurve(h);
            BigDecimal kw = capacityKw.multiply(f).multiply(BigDecimal.valueOf(ratio))
                    .setScale(2, RoundingMode.HALF_UP);
            points.add(new ForecastPoint(h, kw));
        }
        return points;
    }

    /**
     * 日照钟形曲线：6 点到 18 点为白天，正午 12 点最高。
     *
     * @param hour 小时
     * @return 出力比例 0~1
     */
    private double bellCurve(int hour) {
        if (hour < 6 || hour > 18) {
            return 0.0;
        }
        // 以 12 点为中心的抛物线
        double center = 12.0;
        double width = 6.0;
        double x = (hour - center) / width;
        return Math.max(0.0, 1.0 - x * x);
    }
}
