package com.energy.tariff.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 分时电价（TOU）计算引擎。
 *
 * <p>纯 POJO，不依赖 Spring / 数据库，便于单元测试。
 * 输入一组时段价格与一组区间电量，输出峰/平/谷电量与电度电费。</p>
 */
public class TouTariffEngine {

    /**
     * 按区间电量命中的时段累加电费。
     *
     * @param periods  时段价格列表
     * @param intervals 区间电量列表
     * @return 计算结果
     */
    public TouBillResult calculate(List<TariffPeriod> periods, List<IntervalEnergy> intervals) {
        double peak = 0.0;
        double flat = 0.0;
        double valley = 0.0;
        BigDecimal fee = BigDecimal.ZERO;

        for (IntervalEnergy iv : intervals) {
            TariffPeriod hit = match(periods, iv.start());
            if (hit == null) {
                continue;
            }
            double kwh = iv.kwh();
            fee = fee.add(hit.price().multiply(BigDecimal.valueOf(kwh)));
            switch (hit.periodType()) {
                case "peak" -> peak += kwh;
                case "valley" -> valley += kwh;
                default -> flat += kwh;
            }
        }
        return new TouBillResult(peak, flat, valley, fee.setScale(2, RoundingMode.HALF_UP));
    }

    /**
     * 命中时刻所属时段；未命中归入平段（兜底）。
     *
     * @param periods 时段列表
     * @param time    时刻
     * @return 命中时段
     */
    private TariffPeriod match(List<TariffPeriod> periods, java.time.LocalDateTime time) {
        java.time.LocalTime t = time.toLocalTime();
        for (TariffPeriod p : periods) {
            if (p.contains(t)) {
                return p;
            }
        }
        // 未配置的时刻按平段 0 元兜底，避免漏算
        return new TariffPeriod("flat", t, t, BigDecimal.ZERO);
    }
}
