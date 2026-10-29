package com.energy.tariff.engine;

import java.math.BigDecimal;

/**
 * 分时电费计算结果。
 *
 * @param peakKwh   峰段电量
 * @param flatKwh  平段电量
 * @param valleyKwh 谷段电量
 * @param energyFee 电度电费合计
 */
public record TouBillResult(double peakKwh, double flatKwh, double valleyKwh, BigDecimal energyFee) {

    /**
     * 总电量。
     *
     * @return 峰+平+谷
     */
    public double totalKwh() {
        return peakKwh + flatKwh + valleyKwh;
    }
}
