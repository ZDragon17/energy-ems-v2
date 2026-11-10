package com.energy.ai.service;

import com.energy.ai.model.ForecastResult;
import com.energy.common.exception.BusinessException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 负荷预测：同日型（工作日/周末）历史日的近期指数加权逐小时均值。
 *
 * <p>为什么分日型：工商业负荷周末显著低于工作日，混合平均会让周一被周末拉低、周六被工作日抬高。
 * 同日型样本不足 2 天时退化为不分日型的近 7 天加权（basis=recent-weighted），如实标注口径。</p>
 */
@Service
public class LoadForecaster {

    /** 同日型最多取最近 4 天 */
    static final int MAX_SAME_TYPE_DAYS = 4;
    /** 同日型至少 2 天才分型，否则退化 */
    static final int MIN_SAME_TYPE_DAYS = 2;
    /** 退化口径最多取最近 7 天 */
    static final int MAX_RECENT_DAYS = 7;

    /**
     * 预测目标日 24 点负荷。
     *
     * @param daily  历史逐日逐小时平均负荷（日 → 小时 → kW），只使用早于目标日的日期
     * @param target 目标日
     * @return 预测结果（含口径与样本天数）
     * @throws BusinessException 422：无任何可用历史日
     */
    public ForecastResult forecast(Map<LocalDate, Map<Integer, BigDecimal>> daily, LocalDate target) {
        boolean targetWeekend = isWeekend(target);
        List<LocalDate> history = daily.keySet().stream()
                .filter(d -> d.isBefore(target))
                .sorted(Comparator.reverseOrder())
                .toList();
        List<LocalDate> sameType = history.stream()
                .filter(d -> isWeekend(d) == targetWeekend)
                .limit(MAX_SAME_TYPE_DAYS)
                .toList();
        List<LocalDate> used;
        String basis;
        if (sameType.size() >= MIN_SAME_TYPE_DAYS) {
            used = sameType;
            basis = targetWeekend ? "weekend-weighted" : "weekday-weighted";
        } else {
            used = history.stream().limit(MAX_RECENT_DAYS).toList();
            basis = "recent-weighted";
        }
        if (used.isEmpty()) {
            throw new BusinessException(422, "无历史负荷遥测数据，无法预测");
        }
        return new ForecastResult(target, RecencyWeighting.weightedHourly(daily, used), basis, used.size());
    }

    static boolean isWeekend(LocalDate d) {
        DayOfWeek w = d.getDayOfWeek();
        return w == DayOfWeek.SATURDAY || w == DayOfWeek.SUNDAY;
    }
}
