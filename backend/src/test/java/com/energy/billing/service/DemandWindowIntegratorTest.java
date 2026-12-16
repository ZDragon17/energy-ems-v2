package com.energy.billing.service;

import com.energy.billing.service.DemandWindowIntegrator.PowerSample;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link DemandWindowIntegrator} 纯函数测试：15 分钟固定窗口线性积分需量口径。
 */
class DemandWindowIntegratorTest {

    private static final LocalDateTime WS = LocalDateTime.of(2026, 10, 1, 0, 0);
    private static final Duration MAX_GAP = Duration.ofSeconds(300);

    private static PowerSample p(LocalDateTime t, String kw) {
        return new PowerSample(t, new BigDecimal(kw));
    }

    private static PowerSample p(long secondsFromStart, String kw) {
        return p(WS.plusSeconds(secondsFromStart), kw);
    }

    @Test
    @DisplayName("恒 100kW：窗口平均 100")
    void should_averageConstantPower() {
        List<PowerSample> samples = List.of(p(0, "100"), p(300, "100"), p(600, "100"), p(900, "100"));

        BigDecimal avg = DemandWindowIntegrator.windowAverageKw(samples, WS, WS.plusMinutes(15), MAX_GAP);

        assertEquals(0, new BigDecimal("100").compareTo(avg));
    }

    @Test
    @DisplayName("线性爬坡 100→200：窗口平均 150（线性时间积分）")
    void should_integrateLinearly() {
        List<PowerSample> samples = List.of(p(0, "100"), p(900, "200"));

        // 允许间隔放到 15 分钟：本用例只验证积分形状
        BigDecimal avg = DemandWindowIntegrator.windowAverageKw(samples, WS, WS.plusMinutes(15),
                Duration.ofMinutes(15));

        assertEquals(0, new BigDecimal("150").compareTo(avg));
    }

    @Test
    void integratesSubsecondSamplesAtTheEndOfLeapFebruary() {
        LocalDateTime end = LocalDateTime.of(2024, 3, 1, 0, 0);
        List<PowerSample> samples = List.of(p(end.minusSeconds(1), "0"),
                p(end.minusNanos(500_000_000), "100"), p(end.plusNanos(500_000_000), "100"));
        BigDecimal avg = DemandWindowIntegrator.windowAverageKw(samples, end.minusSeconds(1), end, MAX_GAP);
        assertEquals(0, new BigDecimal("75").compareTo(avg));
    }

    @Test
    @DisplayName("30 秒瞬时尖峰 200kW：只抬高所在 15 分钟窗口平均到 150，不按瞬时值结算")
    void should_diluteSpikeIntoWindowAverage() {
        List<PowerSample> samples = List.of(
                p(0, "100"),
                p(450, "200"),   // 00:07:30 尖峰
                p(900, "100"));  // 00:15:00 回落

        // 允许间隔放到 15 分钟：本用例只验证尖峰被窗口时长摊薄
        BigDecimal avg = DemandWindowIntegrator.windowAverageKw(samples, WS, WS.plusMinutes(15),
                Duration.ofMinutes(15));

        // 梯形：(100+200)/2×450 + (200+100)/2×450 = 135000 kW·s / 900 s = 150
        assertEquals(0, new BigDecimal("150").compareTo(avg));
    }

    @Test
    @DisplayName("采样间隔超过阈值：窗口判缺数（返回 null，不猜）")
    void should_returnNull_when_gapExceedsThreshold() {
        List<PowerSample> samples = List.of(p(0, "100"), p(900, "100"));

        assertNull(DemandWindowIntegrator.windowAverageKw(samples, WS, WS.plusMinutes(15), MAX_GAP));
    }

    @Test
    @DisplayName("窗口无基线采样（首样本晚于窗口起点）：缺数")
    void should_returnNull_when_noBaseSample() {
        List<PowerSample> samples = List.of(p(60, "100"), p(900, "100"));

        assertNull(DemandWindowIntegrator.windowAverageKw(samples, WS, WS.plusMinutes(15), MAX_GAP));
    }

    @Test
    @DisplayName("窗口无封口采样（末样本早于窗口终点）：缺数")
    void should_returnNull_when_noSealSample() {
        List<PowerSample> samples = List.of(p(0, "100"), p(600, "100"));

        assertNull(DemandWindowIntegrator.windowAverageKw(samples, WS, WS.plusMinutes(15), MAX_GAP));
    }

    @Test
    @DisplayName("整月逐窗口求最大：10:00 整窗 200kW → 月需量 200，其余窗口 100 不拉低")
    void should_findMonthlyMaxAcrossWindows() {
        // 一天 96 个窗口，每 5 分钟一个样本，10:00–10:15 窗口整窗抬到 200kW
        List<PowerSample> samples = new ArrayList<>();
        LocalDateTime end = WS.plusDays(1);
        for (LocalDateTime t = WS; !t.isAfter(end); t = t.plusSeconds(300)) {
            boolean high = !t.isBefore(WS.plusHours(10)) && t.isBefore(WS.plusHours(10).plusMinutes(20));
            samples.add(new PowerSample(t, high ? new BigDecimal("200") : new BigDecimal("100")));
        }
        BigDecimal max = BigDecimal.ZERO;
        for (LocalDateTime ws = WS; ws.isBefore(end); ws = ws.plusMinutes(15)) {
            BigDecimal avg = DemandWindowIntegrator.windowAverageKw(samples, ws, ws.plusMinutes(15), MAX_GAP);
            assertNotNull(avg, "恒功率连续采样下窗口应完整可算: " + ws);
            if (avg.compareTo(max) > 0) {
                max = avg;
            }
        }
        assertEquals(0, new BigDecimal("200").compareTo(max), "月最大应为整窗 200，而非恒 100 或未限窗的更大值");
    }
}
