package com.energy.ai.strategy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 策略套利估算器单测：逐小时电价 + 容量封顶的稳态日 SOC 仿真。
 *
 * <p>基准场景：100 kW / 2h（容量 200 kWh）、往返效率 0.85、默认 80%/70%（每小时入库 68、放出 70）；
 * 电价 0–3 点 0.30、10–13 点 1.10、其余 0.70。期望值按「取电 = 入库 / 0.85，
 * 收益 = 放出电量 × 当时电价」手算，写在各用例注释里。</p>
 */
class StrategyArbitrageEstimatorTest {

    private static final BigDecimal KW = new BigDecimal("100");
    private static final List<Integer> VALLEY = List.of(0, 1, 2, 3);
    private static final List<Integer> PEAK = List.of(10, 11, 12, 13);

    private final StrategyArbitrageEstimator estimator = new StrategyArbitrageEstimator(2, 0.85);

    private static List<BigDecimal> tou() {
        List<BigDecimal> prices = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            prices.add(new BigDecimal(h <= 3 ? "0.30" : h >= 10 && h <= 13 ? "1.10" : "0.70"));
        }
        return prices;
    }

    private static Map<String, Object> hours(List<Integer> charge, List<Integer> discharge) {
        return Map.of("chargeHours", charge, "dischargeHours", discharge);
    }

    private static List<Integer> range(int from, int toInclusive) {
        return IntStream.rangeClosed(from, toInclusive).boxed().toList();
    }

    @Test
    @DisplayName("谷充峰放：充满 200 kWh 即停、放空即停，日套利 = 220 − 70.59 = 149.41")
    void valleyChargePeakDischarge() {
        var est = estimator.estimate(KW, tou(), hours(VALLEY, PEAK), 7);
        // 入库 68+68+64 = 200 → 取电 235.29 × 0.30 = 70.59；放出 70+70+60 = 200 × 1.10 = 220
        assertEquals(new BigDecimal("149.41"), est.dailyArbitrage());
        assertEquals(new BigDecimal("1045.87"), est.windowArbitrage());
        assertEquals(new BigDecimal("235.29"), est.dailyChargeKwh());
        assertEquals(new BigDecimal("200.00"), est.dailyDischargeKwh());
        assertEquals(new BigDecimal("70.59"), est.dailyChargeCost());
        assertEquals(new BigDecimal("220.00"), est.dailyDischargeRevenue());
        assertEquals(new BigDecimal("200.00"), est.capacityKwh());
        assertEquals(StrategyArbitrageEstimator.DEFAULT_CHARGE_PCT, est.chargePct());
        assertEquals(StrategyArbitrageEstimator.DEFAULT_DISCHARGE_PCT, est.dischargePct());
    }

    @Test
    @DisplayName("策略比例覆盖：容量不封顶时 90%/85% 比默认 80%/70% 多充多放")
    void overriddenPcts() {
        var est = estimator.estimate(KW, tou(), Map.of("chargeHours", List.of(0, 1),
                "dischargeHours", List.of(10, 11), "chargePct", 90, "dischargePct", 85), 1);
        // 入库 76.5×2 = 153 → 取电 180 × 0.30 = 54；放出 85+68 = 153 × 1.10 = 168.3
        assertEquals(new BigDecimal("114.30"), est.dailyArbitrage());
        assertEquals(90, est.chargePct());
        assertEquals(85, est.dischargePct());

        var dflt = estimator.estimate(KW, tou(), hours(List.of(0, 1), List.of(10, 11)), 1);
        // 入库 136 → 取电 160 × 0.30 = 48；放出 70+66 = 136 × 1.10 = 149.6
        assertEquals(new BigDecimal("101.60"), dflt.dailyArbitrage());
    }

    @Test
    @DisplayName("时段配反（峰充谷放）：按当时电价计为负套利；谷段放的是前一日峰段充的电（跨零点稳态）")
    void reversedHoursLoseMoney() {
        var est = estimator.estimate(KW, tou(), hours(PEAK, VALLEY), 7);
        // 稳态日初 SOC = 200：0–3 点放 200 × 0.30 = 60；10–13 点充 235.29 × 1.10 = 258.82
        assertEquals(new BigDecimal("-198.82"), est.dailyArbitrage());
        assertEquals(new BigDecimal("-1391.74"), est.windowArbitrage());
        assertEquals(new BigDecimal("200.00"), est.dailyDischargeKwh());
    }

    @Test
    @DisplayName("全天策略（0–11 充、12–23 放）：放电被容量封顶在 200 kWh，不随小时数线性累加")
    void allDayHoursCappedByCapacity() {
        var est = estimator.estimate(KW, tou(), hours(range(0, 11), range(12, 23)), 1);
        // 0–2 点充满（70.59 元）；12、13 点 70+70 × 1.10 = 154，14 点 60 × 0.70 = 42
        assertEquals(new BigDecimal("200.00"), est.dailyDischargeKwh());
        assertEquals(new BigDecimal("125.41"), est.dailyArbitrage());
    }

    @Test
    @DisplayName("同一小时既充又放：与执行引擎一致按充电执行")
    void conflictHourCharges() {
        var est = estimator.estimate(KW, tou(), hours(List.of(0, 1), List.of(1, 10, 11, 12, 13)), 1);
        assertEquals(List.of(1), est.conflictHours());
        assertEquals(List.of(0, 1), est.chargeHours());
        assertEquals(List.of(10, 11, 12, 13), est.dischargeHours());
        // 0、1 点各入库 68 → 取电 160 × 0.30 = 48；放出 70+66 = 136 × 1.10 = 149.6
        assertEquals(new BigDecimal("101.60"), est.dailyArbitrage());
    }

    @Test
    @DisplayName("往返效率：η=1 时取电 = 入库，日套利 = 220 − 60 = 160")
    void efficiencyAppliedOnChargeSide() {
        var lossless = new StrategyArbitrageEstimator(2, 1.0).estimate(KW, tou(), hours(VALLEY, PEAK), 1);
        assertEquals(new BigDecimal("200.00"), lossless.dailyChargeKwh());
        assertEquals(new BigDecimal("160.00"), lossless.dailyArbitrage());
    }

    @Test
    @DisplayName("储能时长决定容量：1h（100 kWh）时日放电封顶 100")
    void storageHoursSetCapacity() {
        var oneHour = new StrategyArbitrageEstimator(1, 0.85).estimate(KW, tou(), hours(VALLEY, PEAK), 1);
        assertEquals(new BigDecimal("100.00"), oneHour.capacityKwh());
        assertEquals(new BigDecimal("100.00"), oneHour.dailyDischargeKwh());
        // 取电 117.65 × 0.30 = 35.29；放出 100 × 1.10 = 110
        assertEquals(new BigDecimal("74.71"), oneHour.dailyArbitrage());
    }

    @Test
    @DisplayName("单一电价无价差：不抛错，效率损耗如实体现为负套利")
    void flatTariffShowsEfficiencyLoss() {
        var est = estimator.estimate(KW, Collections.nCopies(24, new BigDecimal("0.80")),
                hours(List.of(0, 1), List.of(10, 11)), 7);
        // 取电 160 × 0.80 = 128；放出 136 × 0.80 = 108.8
        assertEquals(new BigDecimal("-19.20"), est.dailyArbitrage());
    }

    @Test
    @DisplayName("方案未覆盖的小时无法定价：不动作并单独列出")
    void unpricedHoursIdle() {
        List<BigDecimal> gap = new ArrayList<>(tou());
        gap.set(0, null);
        gap.set(1, null);
        var est = estimator.estimate(KW, gap, hours(VALLEY, PEAK), 1);
        assertEquals(List.of(0, 1), est.unpricedHours());
        assertEquals(List.of(2, 3), est.chargeHours());
        // 2、3 点入库 136 → 取电 160 × 0.30 = 48；放出 136 × 1.10 = 149.6
        assertEquals(new BigDecimal("101.60"), est.dailyArbitrage());

        // 既冲突又无法定价的小时只算未定价（它不动作），不进冲突列表
        var both = estimator.estimate(KW, gap, hours(VALLEY, List.of(0, 10, 11, 12, 13)), 1);
        assertEquals(List.of(0, 1), both.unpricedHours());
        assertEquals(List.of(), both.conflictHours());
    }

    @Test
    @DisplayName("脏参数：越界/重复小时忽略、比例截断到 0–100；只充不放时稳态既不取电也无收益")
    void dirtyParamsNormalized() {
        var est = estimator.estimate(KW, tou(), Map.of("chargeHours", List.of(0, 1, 1, 24, -1),
                "dischargeHours", List.of(10), "chargePct", 150, "dischargePct", -5), 1);
        assertEquals(List.of(0, 1), est.chargeHours());
        assertEquals(100, est.chargePct());
        assertEquals(0, est.dischargePct());
        assertEquals(new BigDecimal("0.00"), est.dailyChargeKwh());
        assertEquals(new BigDecimal("0.00"), est.dailyArbitrage());
    }

    @Test
    @DisplayName("时段参数判定：两个时段列表都缺省/为空时与执行引擎一样视为不产出动作")
    void actionHoursDetection() {
        assertFalse(StrategyArbitrageEstimator.hasActionHours(Map.of("maxPowerPct", 60)));
        assertFalse(StrategyArbitrageEstimator.hasActionHours(Map.of("chargeHours", List.of())));
        assertTrue(StrategyArbitrageEstimator.hasActionHours(Map.of("dischargeHours", List.of(18))));
    }

    @Test
    @DisplayName("非法输入拒绝：储能功率非正、估算假设越界（启动即失败，不带病产出）")
    void rejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class,
                () -> estimator.estimate(BigDecimal.ZERO, tou(), hours(VALLEY, PEAK), 1));
        assertThrows(IllegalArgumentException.class,
                () -> estimator.estimate(null, tou(), hours(VALLEY, PEAK), 1));
        assertThrows(IllegalArgumentException.class, () -> new StrategyArbitrageEstimator(0, 0.85));
        assertThrows(IllegalArgumentException.class, () -> new StrategyArbitrageEstimator(Double.NaN, 0.85));
        assertThrows(IllegalArgumentException.class, () -> new StrategyArbitrageEstimator(2, 0));
        assertThrows(IllegalArgumentException.class, () -> new StrategyArbitrageEstimator(2, 1.2));
    }
}
