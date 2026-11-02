package com.energy.device.service;

import com.energy.device.service.TelemetryTariffComputeServiceImpl.TelemetryPoint;import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link TelemetryTariffComputeServiceImpl#diffPerMeter} 单元测试：
 * 计费小时增量口径（分表差分 / 增量归属读数桶 / 负增量钳 0 / 尾差估算）。
 */
class TelemetryTariffDiffTest {

    private static final LocalDateTime DAY = LocalDateTime.of(2026, 11, 1, 0, 0);

    private static TelemetryPoint point(int hour, int minute, String value) {
        return new TelemetryPoint(DAY.toLocalDate().atTime(LocalTime.of(hour, minute)),
                new BigDecimal(value));
    }

    private static TelemetryPoint nextDayMidnight(String value) {
        return new TelemetryPoint(DAY.plusDays(1), new BigDecimal(value));
    }

    @Test
    @DisplayName("整点读数 + 次日00:00：增量归属读数所在桶，hour0=0（首读数为基线），总量=末读数−首读数")
    void should_attributeToReadingBucket_when_hourlyReadings() {
        // 00:00=100 起表，每小时 +10，到次日 00:00=340
        java.util.List<TelemetryPoint> points = new java.util.ArrayList<>();
        points.add(point(0, 0, "100"));
        for (int h = 1; h <= 23; h++) {
            points.add(point(h, 0, String.valueOf(100 + 10 * h)));
        }
        points.add(nextDayMidnight("340"));

        double[] out = TelemetryTariffComputeServiceImpl.diffPerMeter(points, DAY);

        assertEquals(0.0, out[0], 1e-9);
        for (int h = 1; h <= 22; h++) {
            assertEquals(10.0, out[h], 1e-9, "hour=" + h);
        }
        // hour23 = (r23−r22) + (r24−r23) = 20（末桶自身增量 + 23→24 尾段）
        assertEquals(20.0, out[23], 1e-9);
    }

    @Test
    @DisplayName("多电表分设备差分：禁止跨电表读数互相差分")
    void should_diffPerMeter_when_twoMeters() {
        // 表A 100→110，表B 5000→5010：正确总量各 10；跨表差分会得出 4900+
        List<TelemetryPoint> meterA = List.of(
                point(0, 0, "100"), point(1, 0, "110"), nextDayMidnight("110"));
        List<TelemetryPoint> meterB = List.of(
                point(0, 0, "5000"), point(1, 0, "5010"), nextDayMidnight("5010"));

        double[] a = TelemetryTariffComputeServiceImpl.diffPerMeter(meterA, DAY);
        double[] b = TelemetryTariffComputeServiceImpl.diffPerMeter(meterB, DAY);

        assertEquals(10.0, a[1], 1e-9);
        assertEquals(0.0, a[23], 1e-9);
        assertEquals(10.0, b[1], 1e-9);
        assertEquals(0.0, b[23], 1e-9);
    }

    @Test
    @DisplayName("负增量（换表/清零）钳 0")
    void should_clampNegativeDelta_when_meterReplaced() {
        List<TelemetryPoint> points = List.of(point(0, 0, "100"), point(1, 0, "50"));
        double[] out = TelemetryTariffComputeServiceImpl.diffPerMeter(points, DAY);
        assertEquals(0.0, out[1], 1e-9);
    }

    @Test
    @DisplayName("无次日00:00读数：按平均小时增量估算尾段并全记入末桶")
    void should_estimateTail_when_noNextDayReading() {
        // 00:00=100、12:00=220（覆盖12小时，平均10/h）：
        // 桶12增量 = 220−100 = 120；尾段 = 10 × (24−12) = 120；全记 hour12 = 240
        List<TelemetryPoint> points = List.of(point(0, 0, "100"), point(12, 0, "220"));
        double[] out = TelemetryTariffComputeServiceImpl.diffPerMeter(points, DAY);

        assertEquals(240.0, out[12], 1e-9);
        for (int h = 0; h < 12; h++) {
            assertEquals(0.0, out[h], 1e-9);
        }
    }

    @Test
    @DisplayName("单桶读数无法估算尾段：按 0（宁可少计）")
    void should_zeroTail_when_singleBucket() {
        List<TelemetryPoint> points = List.of(point(0, 0, "100"), point(0, 30, "160"));
        double[] out = TelemetryTariffComputeServiceImpl.diffPerMeter(points, DAY);
        // last(0)=160 基线（同桶取最新），无第二桶 → 全 0
        assertEquals(0.0, out[0], 1e-9);
        for (int h = 1; h < 24; h++) {
            assertEquals(0.0, out[h], 1e-9);
        }
    }

    @Test
    @DisplayName("30s 采样逐时读数：各桶取桶内末读数差分，不放大")
    void should_useLastReadingInBucket_when_denseSampling() {
        // 每小时桶内两个读数（:00 与 :30），桶增量 = 桶末 − 上桶末
        java.util.List<TelemetryPoint> points = new java.util.ArrayList<>();
        for (int h = 0; h <= 23; h++) {
            points.add(point(h, 0, String.valueOf(100 + 20 * h)));
            points.add(point(h, 30, String.valueOf(110 + 20 * h)));
        }
        points.add(nextDayMidnight("590"));

        double[] out = TelemetryTariffComputeServiceImpl.diffPerMeter(points, DAY);

        // 桶1 = last(1)−last(0) = 130−110 = 20；桶23 = 570−550 = 20；23→24 尾段 = 590−570 = 20
        assertEquals(0.0, out[0], 1e-9);
        assertEquals(20.0, out[1], 1e-9);
        assertEquals(20.0, out[23] - (590 - 570), 1e-9);
        assertEquals(40.0, out[23], 1e-9);
    }
}
