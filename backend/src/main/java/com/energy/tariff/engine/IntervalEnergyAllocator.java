package com.energy.tariff.engine;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 累计读数按相邻区间线性分配到 TOU 时段（纯函数，无 Spring/DB 依赖，不属对外契约）。
 *
 * <p>F4 已获业务确认的口径：</p>
 * <ul>
 *   <li>对每块计费表，按时间升序排列读数；相邻两点 {@code (t0,r0) -> (t1,r1)} 的
 *       增量 {@code r1 - r0} 按重叠时长比例分配到账日窗口 {@code [dayStart, dayStart+1d)}
 *       内，并按 TOU 时段边界（含午夜、非整点）进一步切分；各小段电量之和严格
 *       守恒（窗口内部分精确等于该区间应分得的电量）。</li>
 *   <li>只分配落在账日窗口内的电量；窗口外部分由相邻账日各自分配，两日不重复计、
 *       不外推。</li>
 *   <li>日初/日末缺基线或封口读数、相邻间隔超过 {@code maxGap}、累计读数回退、
 *       同刻冲突：均返回 {@code complete=false} 并拒绝，不静默补量。</li>
 *   <li>同刻同值的重投读数去重。</li>
 * </ul>
 */
public final class IntervalEnergyAllocator {

    private static final MathContext MC = new MathContext(30);

    /** 单块表单点读数（内部值对象，非对外契约） */
    public record Reading(LocalDateTime time, BigDecimal value) {
    }

    /** 一个不可跨价时段/日边界的分配小段 */
    public record Segment(LocalDateTime start, LocalDateTime end, BigDecimal kwh) {
    }

    /** 单表当日分割结果；complete=false 时 rejectReason 说明拒绝原因 */
    public record DaySplit(boolean complete, String rejectReason, List<Segment> segments) {
    }

    private IntervalEnergyAllocator() {
    }

    /**
     * 单表当日区间分配。
     *
     * @param readings 单表读数（可含日边界外样本，用于封口；方法内排序）
     * @param dayStart 账日 00:00（Asia/Shanghai 固定窗口，调用方已标准化）
     * @param maxGap   相邻读数最大允许间隔，超过即判缺数
     * @param periods  TOU 时段表（边界切分用；空表示无价时段边界）
     * @return 分割结果
     */
    public static DaySplit split(List<Reading> readings, LocalDateTime dayStart,
                                 Duration maxGap, List<TariffPeriod> periods) {
        if (dayStart == null) {
            throw new IllegalArgumentException("dayStart 不能为空");
        }
        List<Reading> pts = new ArrayList<>(readings);
        pts.sort(Comparator.comparing(Reading::time));

        // 去重：同刻同值保留一条；同刻不同值拒绝
        List<Reading> deduped = new ArrayList<>();
        for (Reading p : pts) {
            if (!deduped.isEmpty()) {
                Reading prev = deduped.get(deduped.size() - 1);
                if (prev.time().equals(p.time())) {
                    if (prev.value().compareTo(p.value()) != 0) {
                        return new DaySplit(false, "同刻读数冲突: " + p.time()
                                + " 存在不同值 " + prev.value() + " vs " + p.value(), List.of());
                    }
                    continue; // 同刻同值：去重
                }
            }
            deduped.add(p);
        }

        LocalDateTime dayEnd = dayStart.plusDays(1);

        // 日初基线：最后一个 t <= dayStart 的读数
        Reading left = null;
        for (Reading p : deduped) {
            if (!p.time().isAfter(dayStart)) {
                left = p;
            } else {
                break;
            }
        }
        if (left == null) {
            return new DaySplit(false, "日初无基线读数: 缺少 dayStart=" + dayStart + " 之前的累计读数", List.of());
        }
        // 日末封口：最后一个 t >= dayEnd 的读数（取最早满足者）
        Reading right = null;
        for (Reading p : deduped) {
            if (!p.time().isBefore(dayEnd)) {
                right = p;
                break;
            }
        }
        if (right == null) {
            return new DaySplit(false, "日末无封口读数: 缺少 dayEnd=" + dayEnd + " 之后的累计读数", List.of());
        }

        // 构造账日覆盖链：left + (dayStart, dayEnd) 内读数 + right
        List<Reading> chain = new ArrayList<>();
        chain.add(left);
        for (Reading p : deduped) {
            if (p.time().isAfter(dayStart) && p.time().isBefore(dayEnd)) {
                chain.add(p);
            }
        }
        chain.add(right);

        List<Segment> segments = new ArrayList<>();
        for (int i = 0; i < chain.size() - 1; i++) {
            Reading a = chain.get(i);
            Reading b = chain.get(i + 1);
            Duration gap = Duration.between(a.time(), b.time());
            if (gap.isNegative() || gap.isZero()) {
                return new DaySplit(false, "读数序列异常: " + a.time() + " -> " + b.time(), List.of());
            }
            if (gap.compareTo(maxGap) > 0) {
                return new DaySplit(false, "相邻读数间隔超限: " + a.time() + " -> " + b.time()
                        + " 间隔 " + gap.toMinutes() + " 分钟 > 允许 " + maxGap.toMinutes() + " 分钟", List.of());
            }
            BigDecimal delta = b.value().subtract(a.value());
            if (delta.signum() < 0) {
                return new DaySplit(false, "累计读数回退(换表/回零): " + a.time() + "=" + a.value() + " -> "
                        + b.time() + "=" + b.value(), List.of());
            }
            allocatePair(segments, a.time(), b.time(), delta, dayStart, dayEnd, periods);
        }

        return new DaySplit(true, null, segments);
    }

    /**
     * 把一对相邻读数的增量分配到账日窗口内各小段（窗口内守恒）。
     */
    private static void allocatePair(List<Segment> segments, LocalDateTime t0, LocalDateTime t1,
                                     BigDecimal delta, LocalDateTime dayStart, LocalDateTime dayEnd,
                                     List<TariffPeriod> periods) {
        LocalDateTime ws = t0.isAfter(dayStart) ? t0 : dayStart;
        LocalDateTime we = t1.isBefore(dayEnd) ? t1 : dayEnd;
        if (!we.isAfter(ws)) {
            return; // 该区间完全落在账日窗口外，不分配
        }
        BigDecimal totalSeconds = BigDecimal.valueOf(Duration.between(t0, t1).getSeconds());
        if (totalSeconds.signum() <= 0) {
            return;
        }

        Set<LocalTime> boundaryTimes = new LinkedHashSet<>();
        if (periods != null) {
            for (TariffPeriod p : periods) {
                boundaryTimes.add(p.start());
                if (!p.endsAtDayEnd()) {
                    // 「到午夜」的时段不切分：它的结束边界就是账日窗口右端，切出来的小段
                    // 起点落在时段之外（时段按右开区间命中），该段电量会被按 0 计费——
                    // 每日固定少计约 1 秒电量（模拟闭环验收问题 2 的根因之一）。
                    boundaryTimes.add(p.end());
                }
            }
        }
        List<LocalDateTime> cuts = new ArrayList<>();
        cuts.add(ws);
        cuts.add(we);
        for (LocalTime bt : boundaryTimes) {
            LocalDateTime c1 = LocalDateTime.of(dayStart.toLocalDate(), bt);
            if (c1.isAfter(ws) && c1.isBefore(we)) {
                cuts.add(c1);
            }
            LocalDateTime c2 = LocalDateTime.of(dayStart.toLocalDate().plusDays(1), bt);
            if (c2.isAfter(ws) && c2.isBefore(we)) {
                cuts.add(c2);
            }
        }
        cuts.sort(Comparator.naturalOrder());

        // 账日窗口 [ws,we] 应分得的电量（跨窗口区间只取窗口内占比；守恒基准）
        BigDecimal windowSeconds = BigDecimal.valueOf(Duration.between(ws, we).getSeconds());
        BigDecimal dayDelta = delta.multiply(windowSeconds, MC).divide(totalSeconds, MC);
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < cuts.size() - 1; i++) {
            LocalDateTime s = cuts.get(i);
            LocalDateTime e = cuts.get(i + 1);
            if (!e.isAfter(s)) {
                continue;
            }
            BigDecimal segSeconds = BigDecimal.valueOf(Duration.between(s, e).getSeconds());
            BigDecimal kwh = delta.multiply(segSeconds, MC).divide(totalSeconds, MC);
            if (i == cuts.size() - 2) {
                // 最后一段取余数，保证窗口内各段之和精确等于 dayDelta（守恒）
                kwh = dayDelta.subtract(allocated);
            }
            allocated = allocated.add(kwh);
            segments.add(new Segment(s, e, kwh));
        }
    }
}
