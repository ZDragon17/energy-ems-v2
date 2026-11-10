package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;
import com.energy.ai.model.ForecastResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 光伏功率预测：优先用站点历史实发校准，历史不足时退回装机容量 × 日照钟形曲线的理论值。
 * 未接入天气数据源，阴雨日会高估（如实在口径中体现，不宣称气象预测）。
 */
@Service
public class PvForecaster {

    /** 历史校准最少有发电日数 */
    static final int MIN_HISTORY_DAYS = 2;
    /** 历史校准最多取最近天数 */
    static final int MAX_HISTORY_DAYS = 7;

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
     * 历史实发校准预测：有 ≥ {@value #MIN_HISTORY_DAYS} 个有发电的历史日时，按近期加权的逐小时实发
     * 作为目标日预测（自然带入站点朝向/遮挡/季节日照，比理论曲线贴近真实），并截断到装机容量；
     * 历史不足时退回理论曲线（basis=theoretical），不把理论值伪装成校准值。
     *
     * @param capacityKw  装机容量 kW
     * @param actualDaily 历史逐日逐小时平均光伏功率（日 → 小时 → kW），可为空
     * @param target      目标日
     * @return 预测结果（含口径）
     */
    public ForecastResult forecast(BigDecimal capacityKw, Map<LocalDate, Map<Integer, BigDecimal>> actualDaily,
                                   LocalDate target) {
        List<LocalDate> usable = actualDaily.entrySet().stream()
                .filter(e -> e.getKey().isBefore(target))
                // 全天无发电（离线/故障日）不代表日照规律，剔除
                .filter(e -> e.getValue().values().stream().anyMatch(v -> v.signum() > 0))
                .map(Map.Entry::getKey)
                .sorted(Comparator.reverseOrder())
                .limit(MAX_HISTORY_DAYS)
                .toList();
        if (usable.size() < MIN_HISTORY_DAYS) {
            return new ForecastResult(target, forecast(capacityKw), "theoretical", 0);
        }
        List<ForecastPoint> points = RecencyWeighting.weightedHourly(actualDaily, usable).stream()
                .map(p -> new ForecastPoint(p.hour(), p.value().max(BigDecimal.ZERO).min(capacityKw)))
                .toList();
        return new ForecastResult(target, points, "history-calibrated", usable.size());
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
