package com.energy.iot.simulator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/**
 * 遥测模拟曲线引擎（纯逻辑，无 Spring 依赖，可独立单测）。
 *
 * <p>按产品品类生成与物模型对齐的指标（V14 已把 pvPower/chargingPower/
 * chargeKwh/dischargeKwh 补进物模型）。口径按消费方分两类：
 * 累计口径——电表 importKwh（计费按读数差分）与充电桩 chargeKwh（Dashboard 取 MAX），
 * 严格单调不回退（增量钳非负，构造时可从库中已有 MAX 起步）；
 * 增量口径——PCS 的 chargeKwh/dischargeKwh（Revenue 按小时 SUM 聚合、
 * Dashboard 功率曲线按小时 SUM），每拍上报该拍增量，报累计读数会被求和虚高数千倍。</p>
 */
public class SimulatorCurveEngine {

    /** 各品类上报的指标集合（与 V2/V14 物模型对齐，勿随意改名——查询侧按名聚合） */
    public static final Map<String, Set<String>> CATEGORY_METRICS = Map.of(
            "meter", Set.of("activePower", "importKwh", "voltage"),
            "inverter", Set.of("pvPower", "temperature"),
            "pcs", Set.of("soc", "activePower", "temperature", "chargeKwh", "dischargeKwh"),
            "charger", Set.of("chargingPower", "chargeKwh"));

    /** pcs 充放循环的 SOC 边界（%） */
    private static final double SOC_MIN = 20.0;
    private static final double SOC_MAX = 90.0;
    /** 模拟电池容量（kWh）：决定 SOC 变化速率，250 kWh 下整循环约一天 */
    private static final double BATTERY_KWH = 250.0;

    private final String category;
    private final Random random;
    private final double tickHours;

    /** 累计读数（kWh）：importKwh / chargeKwh / dischargeKwh，只增不减 */
    private final Map<String, Double> cumulative = new HashMap<>();

    /** pcs 状态：SOC 值与充放方向（+1 充电 / -1 放电） */
    private double soc = 60.0;
    private int socDirection = 1;

    /** charger 会话状态：剩余会话拍数 / 空闲剩余拍数 / 会话功率（kW） */
    private int sessionTicksLeft = 0;
    private int idleTicksLeft;
    private double sessionPowerKw = 0;

    /** 温度平滑上一拍值，避免剧烈跳变 */
    private Double lastInverterTemp;
    private Double lastPcsTemp;

    /** 上一拍所在日期：充电桩 chargeKwh 是“当日累计”，跨日第一拍清零（Dashboard 按日取 MAX） */
    private java.time.LocalDate lastDay;

    /**
     * @param category       产品品类（须为 CATEGORY_METRICS 的 key）
     * @param tickSeconds    每拍间隔秒数（与调度周期一致，决定累计量差分步长）
     * @param random         随机源（测试可注入固定种子）
     * @param cumulativeBase 累计指标初值（库中 MAX，缺省从 0 起步）
     */
    public SimulatorCurveEngine(String category, long tickSeconds, Random random,
                                Map<String, BigDecimal> cumulativeBase) {
        if (!CATEGORY_METRICS.containsKey(category)) {
            throw new IllegalArgumentException("未知品类: " + category);
        }
        if (tickSeconds <= 0) {
            throw new IllegalArgumentException("tickSeconds 必须为正");
        }
        this.category = category;
        this.random = Objects.requireNonNull(random);
        this.tickHours = tickSeconds / 3600.0;
        cumulativeBase.forEach((k, v) -> cumulative.put(k, v == null ? 0.0 : v.doubleValue()));
        this.idleTicksLeft = randomIdleTicks();
    }

    /**
     * 推进一拍，产出该品类的全部指标（键集合恒等于 CATEGORY_METRICS.get(category)）。
     *
     * @param now 当前时间（决定日负荷/光伏曲线位置）
     * @return 指标名 → 值
     */
    public Map<String, BigDecimal> tick(LocalDateTime now) {
        // 充电桩 chargeKwh 口径=当日累计（V4 种子、Dashboard 按日 MAX 均如此），
        // 不清零则“今日充电量”会带上昨天的读数；电表 importKwh 是真累计，不在此清零
        java.time.LocalDate today = now.toLocalDate();
        if ("charger".equals(category) && lastDay != null && !today.equals(lastDay)) {
            cumulative.put("chargeKwh", 0.0);
        }
        lastDay = today;
        return switch (category) {
            case "meter" -> meterTick(now);
            case "inverter" -> inverterTick(now);
            case "pcs" -> pcsTick(now);
            case "charger" -> chargerTick();
            default -> Map.of();
        };
    }

    /** 电表：日负荷曲线（白天峰、夜间谷、±8% 抖动）+ 单调 importKwh + 220±5 V */
    private Map<String, BigDecimal> meterTick(LocalDateTime now) {
        double hour = now.getHour() + now.getMinute() / 60.0;
        double loadKw;
        if (hour < 6 || hour >= 22) {
            loadKw = 8 + random.nextDouble() * 8;
        } else {
            // 6-22 点正弦日负荷，14 点达峰约 160 kW
            double day = Math.sin(Math.PI * (hour - 6) / 16);
            loadKw = (15 + 145 * day) * (0.92 + random.nextDouble() * 0.16);
        }
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        out.put("activePower", num(loadKw, 2));
        out.put("importKwh", bump("importKwh", loadKw));
        out.put("voltage", num(220 + (random.nextDouble() * 10 - 5), 1));
        return out;
    }

    /** 逆变器：6-18 点抛物线光伏出力（12 点峰值 100 kW，夜间 0）+ 温度缓变 */
    private Map<String, BigDecimal> inverterTick(LocalDateTime now) {
        double hour = now.getHour() + now.getMinute() / 60.0;
        double pvKw = 0;
        if (hour >= 6 && hour < 18) {
            double t = hour - 6;
            pvKw = 100 * (t * (12 - t)) / 36;
            pvKw = Math.max(0, pvKw * (0.95 + random.nextDouble() * 0.1));
        }
        double target = 25 + pvKw / 100 * 18 + random.nextDouble() * 3;
        lastInverterTemp = lastInverterTemp == null ? target : lastInverterTemp * 0.7 + target * 0.3;
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        out.put("pvPower", num(pvKw, 2));
        out.put("temperature", num(lastInverterTemp, 1));
        return out;
    }

    /**
     * pcs：按分时电价策略充放（谷充峰放）+ SOC 约束 + 温度缓变 + 双累计量。
     *
     * <p>充放方向由时刻决定的电价档位给出（谷 0-8 点充、峰 9-12 与 14-19 点放、
     * 平段跟随 SOC：低则充高则放），与真实储能的套利策略一致——此前按 SOC 单向循环，
     * 充放时机与分时电价无关，导致收益里的「峰谷套利」恒为 0（物理上不成立：
     * 只有在峰价放电、谷价充电才有套利）。</p>
     */
    private Map<String, BigDecimal> pcsTick(LocalDateTime now) {
        int tou = touDirection(now);
        if (tou == 0) {
            // 平段/无分时口径：SOC 上下限决定方向
            if (soc >= SOC_MAX) {
                socDirection = -1;
            } else if (soc <= SOC_MIN) {
                socDirection = 1;
            }
        } else {
            socDirection = tou;
        }
        double powerKw = 80 + random.nextDouble() * 60;
        double energyKwh = powerKw * tickHours;
        soc = clamp(soc + socDirection * energyKwh / BATTERY_KWH * 100, SOC_MIN, SOC_MAX);
        double target = 28 + powerKw / 140 * 15 + random.nextDouble() * 4;
        lastPcsTemp = lastPcsTemp == null ? target : lastPcsTemp * 0.7 + target * 0.3;
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        out.put("soc", num(soc, 1));
        // 放电时功率为负（能量流向电网），与套利口径「峰段放电」一致
        out.put("activePower", num(socDirection * powerKw, 2));
        out.put("temperature", num(lastPcsTemp, 1));
        // 充放电量报逐拍增量：Revenue/功率曲线按小时 SUM 聚合，报累计读数会被求和虚高
        out.put("chargeKwh", num(socDirection > 0 ? energyKwh : 0, 3));
        out.put("dischargeKwh", num(socDirection <= 0 ? energyKwh : 0, 3));
        return out;
    }

    /**
     * 时刻对应的充放方向：+1 充 / -1 放 / 0 平段（由 SOC 自决）。
     * 分时边界对齐系统默认分时电价（谷 00-08、峰 09-12 与 14-19、平段其余）。
     */
    private int touDirection(LocalDateTime now) {
        double h = now.getHour() + now.getMinute() / 60.0;
        if (h >= 0 && h < 8) {
            return 1;   // 谷段充电
        }
        if ((h >= 9 && h < 12) || (h >= 14 && h < 19)) {
            return -1;  // 峰段放电
        }
        return 0;       // 平段：按 SOC 自决
    }

    /** 充电桩：随机充电会话（15-45 分钟出力 60-120 kW），会话间空闲为 0 */
    private Map<String, BigDecimal> chargerTick() {
        double powerKw = 0;
        if (sessionTicksLeft > 0) {
            sessionTicksLeft--;
            powerKw = sessionPowerKw * (0.9 + random.nextDouble() * 0.2);
            if (sessionTicksLeft == 0) {
                idleTicksLeft = randomIdleTicks();
            }
        } else if (--idleTicksLeft <= 0) {
            sessionPowerKw = 60 + random.nextDouble() * 60;
            sessionTicksLeft = (int) ((15 + random.nextDouble() * 30) * 60 / (tickHours * 3600));
            powerKw = sessionPowerKw;
        }
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        out.put("chargingPower", num(powerKw, 2));
        out.put("chargeKwh", bump("chargeKwh", Math.max(0, powerKw)));
        return out;
    }

    /** 累计指标递增一拍并返回新值（增量钳制非负，保证不回退） */
    private BigDecimal bump(String metric, double powerKw) {
        double next = cumulative.getOrDefault(metric, 0.0) + Math.max(0, powerKw) * tickHours;
        cumulative.put(metric, next);
        return num(next, 2);
    }

    /** 空闲时长 10-60 分钟换算为拍数 */
    private int randomIdleTicks() {
        return Math.max(1, (int) ((10 + random.nextDouble() * 50) * 60 / (tickHours * 3600)));
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    /** 输出定标：四舍五入 + 非负钳制（抖动可能产生极小负值） */
    private static BigDecimal num(double v, int scale) {
        return BigDecimal.valueOf(v).setScale(scale, RoundingMode.HALF_UP).max(BigDecimal.ZERO);
    }
}
