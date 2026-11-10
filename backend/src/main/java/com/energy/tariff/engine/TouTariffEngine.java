package com.energy.tariff.engine;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private static final Logger log = LoggerFactory.getLogger(TouTariffEngine.class);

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
        int unmatched = 0;
        double unmatchedKwh = 0.0;

        for (IntervalEnergy iv : intervals) {
            TariffPeriod hit = match(periods, iv.start());
            if (hit == null) {
                unmatched++;
                unmatchedKwh += iv.kwh();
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
        if (unmatched > 0) {
            // 未命中 = 时段表没盖住的时间，按 0 元计即漏算电费，必须留痕
            log.warn("TOU period coverage gap: {} intervals ({} kWh) unmatched, billed as 0", unmatched, unmatchedKwh);
        }
        return new TouBillResult(peak, flat, valley, fee.setScale(2, RoundingMode.HALF_UP));
    }

    /**
     * 命中时刻所属时段；未命中返回 null（由 calculate 统一计数告警）。
     *
     * @param periods 时段列表
     * @param time    时刻
     * @return 命中时段；未命中 null
     */
    private TariffPeriod match(List<TariffPeriod> periods, java.time.LocalDateTime time) {
        java.time.LocalTime t = time.toLocalTime();
        for (TariffPeriod p : periods) {
            if (p.contains(t)) {
                return p;
            }
        }
        return null;
    }
}
