package com.energy.iot.simulator;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模拟曲线引擎单测：夜间光伏为 0、累计量严格不回退、
 * 指标名与物模型（V2/V14）对齐、充电会话形态正确。
 */
class SimulatorCurveEngineTest {

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 2, 0, 0);

    private static SimulatorCurveEngine engine(String category, long seed) {
        return new SimulatorCurveEngine(category, 30, new Random(seed), Map.of());
    }

    private static LocalDateTime at(int hour) {
        return BASE.plusHours(hour);
    }

    /** 物模型对齐基准（V2 基础指标 + V14 补齐项），与 SimulatorCurveEngine.CATEGORY_METRICS 双向校验 */
    private static final Map<String, Set<String>> THING_MODEL_METRICS = Map.of(
            "meter", Set.of("activePower", "importKwh", "voltage"),
            "inverter", Set.of("pvPower", "temperature"),
            "pcs", Set.of("soc", "activePower", "temperature", "chargeKwh", "dischargeKwh"),
            "charger", Set.of("chargingPower", "chargeKwh"));

    @Test
    void inverterPvPowerIsZeroAtNight() {
        SimulatorCurveEngine e = engine("inverter", 1);
        for (int hour : new int[]{0, 3, 5, 18, 21, 23}) {
            assertEquals(0, e.tick(at(hour)).get("pvPower").compareTo(BigDecimal.ZERO),
                    hour + " 点应无光伏出力");
        }
    }

    @Test
    void inverterPvPowerPeaksMidday() {
        SimulatorCurveEngine e = engine("inverter", 2);
        double noon = e.tick(at(12)).get("pvPower").doubleValue();
        double morning = e.tick(at(8)).get("pvPower").doubleValue();
        assertTrue(noon > 0, "正午应有光伏出力");
        assertTrue(morning > 0 && noon > morning, "正午出力应高于清晨");
    }

    @Test
    void meterImportKwhNeverDecreases() {
        SimulatorCurveEngine e = engine("meter", 3);
        BigDecimal prev = BigDecimal.valueOf(-1);
        for (int i = 0; i < 500; i++) {
            BigDecimal cur = e.tick(BASE.plus(Duration.ofSeconds(30L * i))).get("importKwh");
            assertTrue(cur.compareTo(prev) >= 0, "第 " + i + " 拍 importKwh 回退: " + prev + " -> " + cur);
            prev = cur;
        }
    }

    @Test
    void meterNightLoadLowerThanDayPeak() {
        SimulatorCurveEngine e = engine("meter", 4);
        double nightMax = 0;
        double dayMax = 0;
        for (int i = 0; i < 60; i++) {
            double v = e.tick(at(2).plus(Duration.ofSeconds(30L * i))).get("activePower").doubleValue();
            nightMax = Math.max(nightMax, v);
        }
        for (int i = 0; i < 60; i++) {
            double v = e.tick(at(14).plus(Duration.ofSeconds(30L * i))).get("activePower").doubleValue();
            dayMax = Math.max(dayMax, v);
        }
        assertTrue(dayMax > nightMax * 2, "白天峰值应显著高于夜间低谷");
    }

    @Test
    void meterVoltageStaysInBand() {
        SimulatorCurveEngine e = engine("meter", 5);
        for (int i = 0; i < 100; i++) {
            double v = e.tick(BASE.plus(Duration.ofSeconds(30L * i))).get("voltage").doubleValue();
            assertTrue(v >= 215 && v <= 225, "电压越带: " + v);
        }
    }

    @Test
    void pcsKwhReportsPerTickIncrementsAndSocBounded() {
        SimulatorCurveEngine e = engine("pcs", 6);
        int chargeTicks = 0;
        int dischargeTicks = 0;
        for (int i = 0; i < 1000; i++) {
            Map<String, BigDecimal> out = e.tick(BASE.plus(Duration.ofSeconds(30L * i)));
            BigDecimal charge = out.get("chargeKwh");
            BigDecimal discharge = out.get("dischargeKwh");
            // PCS 充放电量为逐拍增量口径（Revenue 按小时 SUM 聚合）：单拍不超功率上限的能量，且互斥
            double tickHours = 30.0 / 3600;
            double maxPerTick = 140 * tickHours * 1.1;
            assertTrue(charge.compareTo(BigDecimal.ZERO) >= 0 && charge.doubleValue() <= maxPerTick,
                    "第 " + i + " 拍 chargeKwh 超出单拍增量上界: " + charge);
            assertTrue(discharge.compareTo(BigDecimal.ZERO) >= 0 && discharge.doubleValue() <= maxPerTick,
                    "第 " + i + " 拍 dischargeKwh 超出单拍增量上界: " + discharge);
            assertTrue(charge.doubleValue() == 0 || discharge.doubleValue() == 0,
                    "第 " + i + " 拍充放增量应互斥");
            if (charge.doubleValue() > 0) {
                chargeTicks++;
            }
            if (discharge.doubleValue() > 0) {
                dischargeTicks++;
            }
            double soc = out.get("soc").doubleValue();
            assertTrue(soc >= 20 && soc <= 90, "SOC 越界: " + soc);
            assertTrue(out.get("activePower").doubleValue() >= 0, "activePower 不应为负");
        }
        assertTrue(chargeTicks > 0 && dischargeTicks > 0, "长时间运行后充放电拍都应出现");
    }

    @Test
    void chargerProducesBothIdleAndSessionTicksWithMonotonicKwh() {
        SimulatorCurveEngine e = engine("charger", 7);
        int idleTicks = 0;
        int sessionTicks = 0;
        BigDecimal prevKwh = BigDecimal.ZERO;
        java.time.LocalDate prevDay = BASE.toLocalDate();
        // 2880 拍=一整天，3000 拍会跨午夜：chargeKwh 是“当日累计”，日内单调、跨日清零
        for (int i = 0; i < 3000; i++) {
            LocalDateTime now = BASE.plus(Duration.ofSeconds(30L * i));
            if (!now.toLocalDate().equals(prevDay)) {
                prevKwh = BigDecimal.ZERO;
                prevDay = now.toLocalDate();
            }
            Map<String, BigDecimal> out = e.tick(now);
            double power = out.get("chargingPower").doubleValue();
            if (power == 0) {
                idleTicks++;
            } else {
                assertTrue(power > 0, "会话内功率应为正");
                sessionTicks++;
            }
            BigDecimal kwh = out.get("chargeKwh");
            assertTrue(kwh.compareTo(prevKwh) >= 0, "第 " + i + " 拍 chargeKwh 日内回退");
            prevKwh = kwh;
        }
        assertTrue(idleTicks > 0 && sessionTicks > 0, "长时间运行应同时出现空闲拍与会话拍");
        assertTrue(prevKwh.doubleValue() > 0, "累计充电量应大于 0");
    }

    /** 充电桩 chargeKwh 跨日第一拍清零：今日充电量不得带上昨天的读数。 */
    @Test
    void chargerCumulativeResetsAtDayBoundary() {
        SimulatorCurveEngine e = engine("charger", 7);
        BigDecimal endOfDay = BigDecimal.ZERO;
        for (int i = 0; i < 2880; i++) {
            endOfDay = e.tick(BASE.plus(Duration.ofSeconds(30L * i))).get("chargeKwh");
        }
        assertTrue(endOfDay.doubleValue() > 50, "前一天应已累计出可观的充电量，保证清零断言有意义");

        BigDecimal nextDayFirst = e.tick(BASE.plusDays(1)).get("chargeKwh");
        // 单拍最大增量：约 132 kW × 30s/3600 ≈ 1.1 kWh
        assertTrue(nextDayFirst.doubleValue() < 2, "跨日第一拍应从当日增量起算，实际=" + nextDayFirst);
    }

    /** 电表 importKwh 是真累计读数（计费按差分取电量），跨日绝不能清零。 */
    @Test
    void meterImportKwhKeepsAccumulatingAcrossDays() {
        SimulatorCurveEngine e = engine("meter", 9);
        BigDecimal endOfDay = BigDecimal.ZERO;
        for (int i = 0; i < 2880; i++) {
            endOfDay = e.tick(BASE.plus(Duration.ofSeconds(30L * i))).get("importKwh");
        }
        BigDecimal nextDayFirst = e.tick(BASE.plusDays(1)).get("importKwh");
        assertTrue(nextDayFirst.compareTo(endOfDay) >= 0, "importKwh 跨日不得回退/清零");
    }

    @Test
    void cumulativeResumesFromDatabaseMax() {
        SimulatorCurveEngine e = new SimulatorCurveEngine(
                "meter", 30, new Random(8), Map.of("importKwh", new BigDecimal("12500.00")));
        BigDecimal first = e.tick(at(12)).get("importKwh");
        assertTrue(first.doubleValue() >= 12500.0, "重启后累计读数应从库中 MAX 起步");
    }

    @Test
    void metricsMatchThingModelPerCategory() {
        for (Map.Entry<String, Set<String>> entry : THING_MODEL_METRICS.entrySet()) {
            SimulatorCurveEngine e = engine(entry.getKey(), 9);
            Set<String> emitted = e.tick(at(12)).keySet();
            assertEquals(entry.getValue(), emitted, entry.getKey() + " 指标集应与物模型一致");
            assertEquals(SimulatorCurveEngine.CATEGORY_METRICS.get(entry.getKey()), emitted,
                    entry.getKey() + " 声明指标集与实际产出不一致");
        }
    }

    @Test
    void rejectsUnknownCategory() {
        try {
            new SimulatorCurveEngine("robot", 30, new Random(10), Map.of());
            throw new AssertionError("未知品类应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // 预期路径
        }
    }
}
