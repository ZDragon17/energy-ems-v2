package com.energy.ai.strategy;

import com.energy.ai.service.DispatchOptimizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 策略套利离线估算器（M4.4 离线收益口径）：逐小时电价 + 储能容量封顶的日循环 SOC 仿真。
 *
 * <p>动作口径与执行引擎 {@code StrategyExecuteService.resolveAction} 一致：第 h 小时在 chargeHours
 * 中即充电（同时也在 dischargeHours 中时充电优先），否则在 dischargeHours 中即放电，其余小时不动作；
 * 充/放电功率 = 额定功率 × chargePct/dischargePct（缺省 80%/70%，超出 0–100 按物理上限截断）。</p>
 *
 * <p>能量口径：可用容量 = 额定功率 × 时长（site 只有储能额定功率、无 kWh 字段，时长取配置
 * energy.strategy.eval-storage-hours）；往返效率计入充电侧——从电网取电 E，入库 E × η；
 * 充满即停、放空即停。每小时的取电成本与放电收益都按<u>该小时</u>的实际电价计，
 * 日套利 = Σ放电量×当时电价 − Σ取电量×当时电价，可为负（时段配反、价差抵不过效率损耗）。
 * 方案未覆盖、无法定价的小时不动作（计费引擎对未覆盖时段按 0 元计，此处不放大该缺口）。</p>
 *
 * <p>稳态日：储能逐日循环运行，日初 SOC 取「日末 SOC = 日初 SOC」的最小解——即从空电池起
 * 逐日运行最终收敛到的状态；跨零点的充放（如 23 点充、次日 10 点放）因此计入同一日。</p>
 *
 * <p><b>口径边界（如实声明）</b>：未叠加净负荷封顶（倒送）、未计自放电与 SOC 上下限保留、
 * 未计需量电费；结果用于策略<u>相对排序与灰度推进决策</u>，非财务结算口径，
 * 输入与假设写入 detail_json 供审计复算。</p>
 */
@Component
public class StrategyArbitrageEstimator {

    /** 与执行引擎 / DispatchOptimizer 默认值同源 */
    public static final int DEFAULT_CHARGE_PCT = DispatchOptimizer.DEFAULT_CHARGE_PCT;
    public static final int DEFAULT_DISCHARGE_PCT = DispatchOptimizer.DEFAULT_DISCHARGE_PCT;

    private static final int HOURS = 24;
    /** 稳态 SOC 二分轮数：容量 / 2^50 远小于 1 Wh */
    private static final int BISECT_ROUNDS = 50;

    private final double storageHours;
    private final double roundTripEfficiency;

    /**
     * @param storageHours        储能时长（h），可用容量 = 额定功率 × 时长
     * @param roundTripEfficiency 往返效率 (0,1]，计入充电侧
     */
    public StrategyArbitrageEstimator(
            @Value("${energy.strategy.eval-storage-hours:2}") double storageHours,
            @Value("${energy.strategy.eval-round-trip-efficiency:0.85}") double roundTripEfficiency) {
        if (!(storageHours > 0)) {
            throw new IllegalArgumentException("energy.strategy.eval-storage-hours 须为正: " + storageHours);
        }
        if (!(roundTripEfficiency > 0 && roundTripEfficiency <= 1)) {
            throw new IllegalArgumentException(
                    "energy.strategy.eval-round-trip-efficiency 须在 (0,1]: " + roundTripEfficiency);
        }
        this.storageHours = storageHours;
        this.roundTripEfficiency = roundTripEfficiency;
    }

    public double storageHours() {
        return storageHours;
    }

    public double roundTripEfficiency() {
        return roundTripEfficiency;
    }

    /**
     * 估算结果（稳态日口径，金额单位元、电量单位 kWh；窗口套利 = 日套利 × 天数）。
     *
     * @param dailyArbitrage        日套利 = 放电收益 − 充电成本（两项各自先到分；可为负）
     * @param windowArbitrage       窗口套利
     * @param dailyChargeKwh        日电网取电量（含效率损耗）
     * @param dailyDischargeKwh     日放电量
     * @param dailyChargeCost       日充电成本
     * @param dailyDischargeRevenue 日放电收益
     * @param capacityKwh           可用容量
     * @param chargeHours           实际充电小时（含与放电冲突、按充电执行的小时）
     * @param dischargeHours        实际放电小时
     * @param conflictHours         同时出现在两个列表中、且可定价的小时（按执行引擎口径充电）
     * @param unpricedHours         方案未覆盖、无法定价而不动作的小时
     * @param chargePct             充电功率比例（%）
     * @param dischargePct          放电功率比例（%）
     */
    public record Estimate(BigDecimal dailyArbitrage, BigDecimal windowArbitrage,
                           BigDecimal dailyChargeKwh, BigDecimal dailyDischargeKwh,
                           BigDecimal dailyChargeCost, BigDecimal dailyDischargeRevenue,
                           BigDecimal capacityKwh,
                           List<Integer> chargeHours, List<Integer> dischargeHours,
                           List<Integer> conflictHours, List<Integer> unpricedHours,
                           int chargePct, int dischargePct) {
    }

    /**
     * 是否含时段参数：chargeHours 与 dischargeHours 都缺省/为空时执行引擎不产出动作
     * （需量保护/备用电源等需实时遥测决策的模式），离线套利无从估算。
     */
    public static boolean hasActionHours(Map<String, Object> params) {
        return !intList(params.get("chargeHours")).isEmpty()
                || !intList(params.get("dischargeHours")).isEmpty();
    }

    /**
     * 按策略动作参数估算窗口套利。
     *
     * @param batteryKw    储能额定功率（kW）
     * @param hourlyPrices 逐小时电价（24 项，未覆盖小时为 null）
     * @param params       执行引擎口径的动作参数（chargeHours/dischargeHours/chargePct/dischargePct）
     * @param days         评估窗口天数
     * @return 估算结果
     */
    public Estimate estimate(BigDecimal batteryKw, List<BigDecimal> hourlyPrices,
                             Map<String, Object> params, int days) {
        if (batteryKw == null || batteryKw.signum() <= 0) {
            throw new IllegalArgumentException("储能额定功率必须为正: " + batteryKw);
        }
        if (hourlyPrices == null || hourlyPrices.size() != HOURS) {
            throw new IllegalArgumentException("逐小时电价须为 24 项");
        }
        if (days < 1) {
            throw new IllegalArgumentException("评估天数须 ≥ 1: " + days);
        }
        TreeSet<Integer> charge = hourSet(params.get("chargeHours"));
        TreeSet<Integer> discharge = hourSet(params.get("dischargeHours"));
        List<Integer> unpriced = new ArrayList<>();
        for (int h = 0; h < HOURS; h++) {
            if (hourlyPrices.get(h) == null && (charge.contains(h) || discharge.contains(h))) {
                unpriced.add(h);
            }
        }
        charge.removeAll(unpriced);
        discharge.removeAll(unpriced);
        // 先剔除无法定价的小时再判冲突：冲突列表只含真正按充电执行的小时
        List<Integer> conflict = charge.stream().filter(discharge::contains).toList();
        discharge.removeAll(conflict);
        int chargePct = clampPct(intParam(params, "chargePct", DEFAULT_CHARGE_PCT));
        int dischargePct = clampPct(intParam(params, "dischargePct", DEFAULT_DISCHARGE_PCT));

        int[] action = new int[HOURS];
        charge.forEach(h -> action[h] = 1);
        discharge.forEach(h -> action[h] = -1);
        double kw = batteryKw.doubleValue();
        DaySim day = new DaySim(action, kw * storageHours,
                kw * chargePct / 100.0 * roundTripEfficiency, kw * dischargePct / 100.0, roundTripEfficiency);
        Flows flows = new Flows();
        day.run(day.steadyStartSoc(), hourlyPrices, flows);

        // 收益、成本各自先到分，日套利由两者相减：明细三项可直接对账
        BigDecimal cost = flows.cost.setScale(2, RoundingMode.HALF_UP);
        BigDecimal revenue = flows.revenue.setScale(2, RoundingMode.HALF_UP);
        BigDecimal daily = revenue.subtract(cost);
        return new Estimate(daily, daily.multiply(BigDecimal.valueOf(days)),
                flows.drawnKwh.setScale(2, RoundingMode.HALF_UP), flows.dischargedKwh.setScale(2, RoundingMode.HALF_UP),
                cost, revenue,
                kwh(day.capacity()), List.copyOf(charge), List.copyOf(discharge), conflict, List.copyOf(unpriced),
                chargePct, dischargePct);
    }

    /**
     * 一日 24 小时的动作表（+1 充 / −1 放 / 0 不动作）与储能物理参数（kWh、每小时入库/放出上限）。
     */
    private record DaySim(int[] action, double capacity, double stepIn, double stepOut, double efficiency) {

        /** 从 startSoc 跑一日，返回日末 SOC；flows 非空时按当时电价累计电量与金额 */
        double run(double startSoc, List<BigDecimal> prices, Flows flows) {
            double soc = startSoc;
            for (int h = 0; h < HOURS; h++) {
                if (action[h] > 0) {
                    double stored = Math.min(capacity, soc + stepIn) - soc;
                    soc += stored;
                    if (flows != null) {
                        flows.charge(stored / efficiency, prices.get(h));
                    }
                } else if (action[h] < 0) {
                    double out = Math.min(soc, stepOut);
                    soc -= out;
                    if (flows != null) {
                        flows.discharge(out, prices.get(h));
                    }
                }
            }
            return soc;
        }

        /**
         * 稳态日初 SOC：每步都是「加/减后截断到 [0, 容量]」，日末 − 日初 随日初单调不增，
         * 故从空电池起逐日运行收敛到的最小不动点可二分求得。
         */
        double steadyStartSoc() {
            if (run(0, null, null) <= 0) {
                return 0;
            }
            double lo = 0;
            double hi = capacity;
            for (int i = 0; i < BISECT_ROUNDS; i++) {
                double mid = (lo + hi) / 2;
                if (run(mid, null, null) <= mid) {
                    hi = mid;
                } else {
                    lo = mid;
                }
            }
            return hi;
        }
    }

    /**
     * 一日电量与金额累计：SOC 仿真用 double；每小时电量（充电为折算到电网侧后的取电量，放电为放出量）
     * 先按 HALF_UP 量化到 1e-6 kWh，再按 BigDecimal 累加与计价。double 末位噪声（如 80.00000000000001）
     * 会让恰落在半分/半个 0.01 kWh 上的合计四舍五入方向随机，量化后按 detail_json 输入重跑同一算法可逐分复现。
     */
    private static final class Flows {
        private static final int HOURLY_KWH_SCALE = 6;

        private BigDecimal drawnKwh = BigDecimal.ZERO;
        private BigDecimal dischargedKwh = BigDecimal.ZERO;
        private BigDecimal cost = BigDecimal.ZERO;
        private BigDecimal revenue = BigDecimal.ZERO;

        void charge(double kwh, BigDecimal price) {
            BigDecimal q = quantize(kwh);
            drawnKwh = drawnKwh.add(q);
            cost = cost.add(q.multiply(price));
        }

        void discharge(double kwh, BigDecimal price) {
            BigDecimal q = quantize(kwh);
            dischargedKwh = dischargedKwh.add(q);
            revenue = revenue.add(q.multiply(price));
        }

        private static BigDecimal quantize(double kwh) {
            return BigDecimal.valueOf(kwh).setScale(HOURLY_KWH_SCALE, RoundingMode.HALF_UP);
        }
    }

    private static BigDecimal kwh(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }

    private static int clampPct(int pct) {
        return Math.max(0, Math.min(100, pct));
    }

    /** 时段列表 → 0–23 内去重有序集合（越界小时执行引擎永不命中，等价忽略） */
    private static TreeSet<Integer> hourSet(Object raw) {
        TreeSet<Integer> hours = new TreeSet<>();
        for (int h : intList(raw)) {
            if (h >= 0 && h < HOURS) {
                hours.add(h);
            }
        }
        return hours;
    }

    /** 解析口径同执行引擎 intList：数字取整、字符串按整数解析 */
    private static List<Integer> intList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .map(v -> v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v)))
                .toList();
    }

    private static int intParam(Map<String, Object> params, String key, int defaultVal) {
        Object v = params.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? defaultVal : Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }
}
