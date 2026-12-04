package com.energy.billing.service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 15 分钟固定窗口需量积分器（纯函数，无 Spring/DB 依赖）。
 *
 * <p>对窗口 {@code [ws, we)} 内的功率采样按线性插值（梯形积分）求时间平均功率：
 * 相邻采样之间功率视为线性变化，瞬时尖峰只影响其所在窗口的平均值。
 * 窗口必须被相邻采样完整覆盖（存在 {@code t <= ws} 的基线样本与 {@code t >= we}
 * 的封口样本，且链上相邻采样间隔不超过 {@code maxGap}），否则返回 {@code null}
 * 表示数据不完整——不得把缺数当 0、不得用别的窗口最大值冒充。</p>
 */
public final class DemandWindowIntegrator {

    private static final MathContext MC = new MathContext(28);

    /** 单点功率采样（内部值对象，非对外契约） */
    public record PowerSample(LocalDateTime time, BigDecimal kw) {
    }

    private DemandWindowIntegrator() {
    }

    /**
     * 窗口平均功率。
     *
     * @param sorted 按时间升序的功率采样
     * @param ws     窗口起点（含）
     * @param we     窗口终点（不含）
     * @param maxGap 相邻采样最大允许间隔
     * @return 平均功率 kW；数据不完整返回 null
     */
    public static BigDecimal windowAverageKw(List<PowerSample> sorted, LocalDateTime ws, LocalDateTime we,
                                             Duration maxGap) {
        if (sorted == null || sorted.size() < 2 || ws == null || we == null || !we.isAfter(ws)) {
            return null;
        }
        int base = sampleBoundary(sorted, ws, true) - 1;
        int end = sampleBoundary(sorted, we, false);
        if (base < 0 || end == sorted.size()) {
            return null;
        }

        BigDecimal area = BigDecimal.ZERO; // kW·s
        for (int k = base; k < end; k++) {
            PowerSample a = sorted.get(k);
            PowerSample b = sorted.get(k + 1);
            Duration gap = Duration.between(a.time(), b.time());
            if (gap.isNegative() || gap.isZero() || gap.compareTo(maxGap) > 0) {
                return null; // 采样间隔超限 = 缺数
            }
            LocalDateTime s = a.time().isBefore(ws) ? ws : a.time();
            LocalDateTime e = b.time().isAfter(we) ? we : b.time();
            BigDecimal pA = interpolate(a, b, s, gap);
            BigDecimal pB = interpolate(a, b, e, gap);
            area = area.add(pA.add(pB, MC).divide(BigDecimal.valueOf(2), MC)
                    .multiply(seconds(Duration.between(s, e)), MC), MC);
        }
        return area.divide(seconds(Duration.between(ws, we)), MC);
    }

    private static int sampleBoundary(List<PowerSample> samples, LocalDateTime time, boolean afterEqual) {
        int low = 0;
        int high = samples.size();
        while (low < high) {
            int mid = low + (high - low) / 2;
            int order = samples.get(mid).time().compareTo(time);
            if (order < 0 || (afterEqual && order == 0)) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    private static BigDecimal seconds(Duration elapsed) {
        return elapsed.getNano() == 0 ? BigDecimal.valueOf(elapsed.getSeconds())
                : BigDecimal.valueOf(elapsed.getSeconds()).add(BigDecimal.valueOf(elapsed.getNano(), 9));
    }

    /** 线性插值：a.time -> b.time 之间 t 时刻的功率 */
    private static BigDecimal interpolate(PowerSample a, PowerSample b, LocalDateTime t, Duration gap) {
        if (t.equals(a.time())) {
            return a.kw();
        }
        if (t.equals(b.time())) {
            return b.kw();
        }
        BigDecimal fraction = seconds(Duration.between(a.time(), t)).divide(seconds(gap), MC);
        return a.kw().add(b.kw().subtract(a.kw(), MC).multiply(fraction, MC), MC);
    }
}
