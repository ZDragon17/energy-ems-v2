package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 按日近期指数加权的逐小时均值（负荷与光伏预测共用）。
 *
 * <p>为什么加权：工商业负荷与光伏出力随生产计划/季节漂移，越近的日子越有代表性；
 * 衰减系数 0.7 使最近 4 天贡献约 76% 权重，既跟随近期变化又不被单日异常主导。</p>
 */
final class RecencyWeighting {

    /** 日衰减系数：第 k 近的一天权重 = DECAY^k */
    static final double DECAY = 0.7;

    private RecencyWeighting() {
    }

    /**
     * 逐小时加权均值。
     *
     * @param daily      日 → (小时 → 值)
     * @param daysByRecency 参与计算的日期，按近到远排序
     * @return 24 点；某小时所有样本日都缺数据时为 0
     */
    static List<ForecastPoint> weightedHourly(Map<LocalDate, Map<Integer, BigDecimal>> daily,
                                              List<LocalDate> daysByRecency) {
        List<ForecastPoint> points = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            double sum = 0;
            double weightSum = 0;
            for (int k = 0; k < daysByRecency.size(); k++) {
                BigDecimal v = daily.get(daysByRecency.get(k)).get(h);
                if (v == null) {
                    continue;
                }
                double w = Math.pow(DECAY, k);
                sum += w * v.doubleValue();
                weightSum += w;
            }
            double value = weightSum == 0 ? 0 : sum / weightSum;
            points.add(new ForecastPoint(h, BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP)));
        }
        return points;
    }
}
