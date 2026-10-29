package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 充放电策略优化建议：谷充峰放。
 */
@Service
public class DispatchOptimizer {

    /**
     * 生成次日充放电计划。
     *
     * @param batteryKw 储能额定功率 kW
     * @return 充电计划 / 放电计划 / 预期套利收益
     */
    public Recommendation recommend(BigDecimal batteryKw) {
        List<ForecastPoint> chargePlan = new ArrayList<>();
        List<ForecastPoint> dischargePlan = new ArrayList<>();

        // 谷段 00:00-08:00 充电 80%
        for (int h = 0; h < 8; h++) {
            chargePlan.add(new ForecastPoint(h, batteryKw.multiply(new BigDecimal("0.80")).setScale(2, RoundingMode.HALF_UP)));
        }
        // 峰段 09:00-12:00、14:00-19:00 放电 70%
        int[] peakHours = {9, 10, 11, 14, 15, 16, 17, 18};
        for (int h : peakHours) {
            dischargePlan.add(new ForecastPoint(h, batteryKw.multiply(new BigDecimal("0.70")).setScale(2, RoundingMode.HALF_UP)));
        }

        // 预期套利收益 = 放电电量 * (峰价 - 谷价)
        BigDecimal chargeHours = new BigDecimal(chargePlan.size());
        BigDecimal dischargeHours = new BigDecimal(dischargePlan.size());
        BigDecimal priceDiff = new BigDecimal("0.75"); // 1.05 - 0.30
        BigDecimal expected = batteryKw.multiply(new BigDecimal("0.70"))
                .multiply(dischargeHours).multiply(priceDiff)
                .setScale(2, RoundingMode.HALF_UP);
        return new Recommendation(chargePlan, dischargePlan, expected);
    }

    /**
     * 推荐结果。
     *
     * @param chargePlan      充电计划
     * @param dischargePlan   放电计划
     * @param expectedArbitrage 预期日套利收益（元）
     */
    public record Recommendation(List<ForecastPoint> chargePlan,
                                 List<ForecastPoint> dischargePlan,
                                 BigDecimal expectedArbitrage) {
    }
}
