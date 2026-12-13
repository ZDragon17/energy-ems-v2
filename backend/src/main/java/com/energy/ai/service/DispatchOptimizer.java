package com.energy.ai.service;

import com.energy.ai.model.ForecastPoint;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffTouPeriod;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 充放电策略优化建议：谷充峰放。
 *
 * <p>时段与价差从 tariff 生效方案的 TOU 时段推导（不再写死 0.75 价差与固定时段）：
 * 谷 = 价格最低的时段集合（支持多段谷），峰 = 价格最高的时段集合；
 * 价差 = 峰价 − 谷价。充/放电功率比例默认 80%/70%，可由调用方从
 * dispatch_strategy.params_json 覆盖（参考 StrategyExecuteService.readParams 模式）。</p>
 */
@Service
public class DispatchOptimizer {

    /** 默认充电功率比例（%） */
    public static final int DEFAULT_CHARGE_PCT = 80;
    /** 默认放电功率比例（%） */
    public static final int DEFAULT_DISCHARGE_PCT = 70;

    /**
     * 生成次日充放电计划。
     *
     * @param batteryKw    储能额定功率 kW
     * @param chargePct    充电功率比例（%）
     * @param dischargePct 放电功率比例（%）
     * @param window       TOU 谷/峰窗口（含价格）
     * @return 充电计划 / 放电计划 / 预期套利收益
     */
    public Recommendation recommend(BigDecimal batteryKw, int chargePct, int dischargePct, TouWindow window) {
        return recommend(batteryKw, chargePct, dischargePct, window, null);
    }

    /**
     * 生成次日充放电计划（净负荷约束版）。
     *
     * <p>为什么按净负荷封顶：峰段放电超过「负荷 − 光伏」的部分会倒送电网，多数工商业并网协议
     * 不结算倒送电量，按额定比例放电会高估套利。净负荷为空时与无约束版完全一致。</p>
     *
     * @param netLoad 目标日逐小时净负荷（负荷预测 − 光伏预测，kW），可为 null
     */
    public Recommendation recommend(BigDecimal batteryKw, int chargePct, int dischargePct, TouWindow window,
                                    List<ForecastPoint> netLoad) {
        // 比例截断（与离线评估 clampPct 同口径）：params_json 配 500/负数会产出
        // 超额定/负功率计划（推荐侧此前无截断，评估侧有）
        chargePct = Math.max(0, Math.min(100, chargePct));
        dischargePct = Math.max(0, Math.min(100, dischargePct));
        List<ForecastPoint> chargePlan = new ArrayList<>();
        for (int h : window.valleyHours()) {
            chargePlan.add(new ForecastPoint(h, pct(batteryKw, chargePct)));
        }
        List<ForecastPoint> dischargePlan = new ArrayList<>();
        BigDecimal dischargeKwh = BigDecimal.ZERO;
        for (int h : window.peakHours()) {
            BigDecimal kw = capByNetLoad(pct(batteryKw, dischargePct), netLoad, h);
            dischargePlan.add(new ForecastPoint(h, kw));
            dischargeKwh = dischargeKwh.add(kw);
        }

        // 预期套利收益 = 放电电量（逐小时 kW × 1h 累加）× (峰价 − 谷价)
        BigDecimal priceDiff = window.peakPrice().subtract(window.valleyPrice());
        BigDecimal expected = dischargeKwh.multiply(priceDiff).setScale(2, RoundingMode.HALF_UP);
        return new Recommendation(chargePlan, dischargePlan, expected);
    }

    private static BigDecimal capByNetLoad(BigDecimal kw, List<ForecastPoint> netLoad, int hour) {
        if (netLoad == null) {
            return kw;
        }
        return netLoad.stream().filter(p -> p.hour() == hour).findFirst()
                .map(p -> kw.min(p.value().max(BigDecimal.ZERO)).setScale(2, RoundingMode.HALF_UP))
                .orElse(kw);
    }

    private static BigDecimal pct(BigDecimal batteryKw, int pct) {
        return batteryKw.multiply(new BigDecimal(pct))
                .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
    }

    /**
     * 从 TOU 时段推导谷/峰窗口（纯函数，便于单测）。
     *
     * <p>口径：谷价 = 全时段最低价，谷段 = 命中最低价的所有小时（支持多段谷）；
     * 峰价 = 全时段最高价，峰段 = 命中最高价的所有小时。按时段边界逐小时命中
     * （跨天时段由 TariffPeriod.contains 语义处理）。无时段时拒绝——无电价方案返回明确错误而不是默认计划；
     * 单一电价（谷价=峰价）仍可推导（谷段=峰段=全天），是否生成计划由调用方按价差判断。</p>
     *
     * @param periods 生效方案的 TOU 时段
     * @return 谷/峰窗口
     */
    public static TouWindow resolveWindow(List<TariffTouPeriod> periods) {
        if (periods == null || periods.isEmpty()) {
            throw new BusinessException("费率方案无分时时段，无法生成充放电计划");
        }
        BigDecimal min = periods.stream().map(TariffTouPeriod::getPrice)
                .min(BigDecimal::compareTo).orElseThrow();
        BigDecimal max = periods.stream().map(TariffTouPeriod::getPrice)
                .max(BigDecimal::compareTo).orElseThrow();
        List<Integer> valleyHours = new ArrayList<>();
        List<Integer> peakHours = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            java.time.LocalTime t = java.time.LocalTime.of(h, 0);
            for (TariffTouPeriod p : periods) {
                if (contains(p, t)) {
                    if (p.getPrice().compareTo(min) == 0) {
                        valleyHours.add(h);
                    }
                    if (p.getPrice().compareTo(max) == 0) {
                        peakHours.add(h);
                    }
                    break; // 一小时只归属一个时段（与计费引擎 match 顺序一致）
                }
            }
        }
        if (valleyHours.isEmpty() || peakHours.isEmpty()) {
            throw new BusinessException("TOU 时段未推导出谷/峰段，无法生成充放电计划");
        }
        return new TouWindow(valleyHours, peakHours, min, max);
    }

    /**
     * 逐小时电价（纯函数）：第 h 小时取 h:00 命中的首个时段价格，与 {@link #resolveWindow} 同一归属口径。
     *
     * <p>未被任何时段覆盖的小时为 null——计费引擎对未覆盖时段按 0 元计并告警，
     * 调用方须自行决定如何对待（离线套利估算把它视为不可交易小时）。</p>
     *
     * @param periods 生效方案的 TOU 时段
     * @return 长度 24 的价格列表（元/kWh），未覆盖小时为 null
     */
    public static List<BigDecimal> hourlyPrices(List<TariffTouPeriod> periods) {
        if (periods == null || periods.isEmpty()) {
            throw new BusinessException("费率方案无分时时段，无法生成逐小时电价");
        }
        List<BigDecimal> prices = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            java.time.LocalTime t = java.time.LocalTime.of(h, 0);
            BigDecimal price = null;
            for (TariffTouPeriod p : periods) {
                if (contains(p, t)) {
                    price = p.getPrice();
                    break;
                }
            }
            prices.add(price);
        }
        return prices;
    }

    /**
     * 按整点取样的时段命中判断，仅用于调度寻优。
     *
     * <p>与结算引擎 {@link com.energy.tariff.engine.TariffPeriod#contains(java.time.LocalTime)}
     * 不同：这里只判断整点时刻，且「到午夜」（含 23:59:59 与 24:00 写法）按跨日区间的右开语义处理；
     * 结算侧对午夜收口另作含端点处理。两者用途不同，勿共用判断结果。</p>
     */
    private static boolean contains(TariffTouPeriod p, java.time.LocalTime t) {
        java.time.LocalTime start = p.getStartTime();
        java.time.LocalTime end = p.getEndTime();
        if (end.isAfter(start)) {
            return !t.isBefore(start) && t.isBefore(end);
        }
        if (end.equals(start)) {
            return false;
        }
        // 跨天时段（含 pgjdbc 把 '24:00' 读成 23:59:59.999999999 的形态）
        return !t.isBefore(start) || t.isBefore(end);
    }

    /**
     * TOU 谷/峰窗口（值对象）。
     *
     * @param valleyHours 谷段小时（0-23，支持多段）
     * @param peakHours   峰段小时（0-23）
     * @param valleyPrice 谷价（元/kWh，全时段最低价）
     * @param peakPrice   峰价（元/kWh，全时段最高价）
     */
    public record TouWindow(List<Integer> valleyHours, List<Integer> peakHours,
                            BigDecimal valleyPrice, BigDecimal peakPrice) {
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
