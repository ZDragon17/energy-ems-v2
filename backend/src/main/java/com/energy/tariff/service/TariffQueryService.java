package com.energy.tariff.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.StepPrice;
import com.energy.tariff.engine.SteppedTariffEngine;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.engine.TouBillResult;
import com.energy.tariff.engine.TouCoverage;
import com.energy.tariff.engine.TouTariffEngine;
import com.energy.tariff.entity.TariffDemand;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffStep;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffDemandMapper;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffStepMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * 费率计算实现：从 DB 装配 {@link TariffPeriod}，按方案 mode 路由计算引擎。
 *
 * <p>账期日口径：历史账单/补算必须走 {@code calculateTou(siteId, onDate, intervals)}
 * —— 优先消费账期日不可变快照（TariffSnapshotProvider，由 billing 模块提供），
 * 快照缺失（实时场景）才回退活表按 effective_date &le; onDate 选方案。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TariffQueryService implements ITariffComputeService {

    private final TariffSchemeMapper schemeMapper;
    private final TariffTouPeriodMapper periodMapper;
    private final TariffStepMapper stepMapper;
    private final TariffDemandMapper demandMapper;
    private final ObjectProvider<TariffSnapshotProvider> snapshotProvider;

    @Override
    public TouBillResult calculateTou(Long siteId, List<IntervalEnergy> intervals) {
        return calculateTou(siteId, LocalDate.now(), intervals);
    }

    @Override
    public TouBillResult calculateTou(Long siteId, LocalDate onDate, List<IntervalEnergy> intervals) {
        // 快照优先：账单链路（BillDailyService 生成前已建快照）以不可变快照计价，
        // 运营改活表不再影响历史复算口径（复审 P0-1 修复）
        TariffSnapshotView snap = snapshotProvider.stream().findFirst()
                .map(p -> p.findForDate(siteId, onDate)).orElse(null);
        if (snap != null) {
            return computeFromSnapshot(siteId, onDate, snap, intervals);
        }

        TariffScheme scheme = findEffectiveScheme(siteId, onDate);
        if (scheme == null) {
            throw new BusinessException(404, "站点未配置生效费率方案: siteId=" + siteId);
        }
        List<TariffPeriod> periods = periodMapper.selectList(
                        new LambdaQueryWrapper<TariffTouPeriod>()
                                .eq(TariffTouPeriod::getSchemeId, scheme.getId())
                                // 与快照链同序（orderByAsc startTime）：重叠/同起点时段在
                                // 快照前后归属一致，避免活表/快照两条链各选不同行
                                .orderByAsc(TariffTouPeriod::getStartTime))
                .stream()
                .map(p -> new TariffPeriod(p.getPeriodType(), p.getStartTime(), p.getEndTime(), p.getPrice()))
                .toList();

        String mode = scheme.getMode() == null ? "tou" : scheme.getMode();
        return switch (mode) {
            case "tou" -> {
                warnCoverageGaps("scheme=" + scheme.getId(), periods);
                yield new TouTariffEngine().calculate(periods, intervals);
            }
            case "stepped" -> {
                // 阶梯模式无峰平谷概念：全部电量记平段，按档位单价计算电费
                double totalKwh = intervals.stream().mapToDouble(IntervalEnergy::kwh).sum();
                List<StepPrice> steps = stepMapper.selectList(
                                new LambdaQueryWrapper<TariffStep>()
                                        .eq(TariffStep::getSchemeId, scheme.getId()))
                        .stream()
                        .map(s -> new StepPrice(
                                s.getUpperKwh() == null ? null : s.getUpperKwh().doubleValue(), s.getPrice()))
                        .toList();
                yield steppedResult("scheme=" + scheme.getId(), steps, totalKwh);
            }
            case "demand" -> throw new BusinessException(
                    "需量计费方案不支持电度电费分时段拆分, 请改用 tou 方案: scheme=" + scheme.getId());
            default -> throw new BusinessException("未知计费模式: " + mode);
        };
    }

    /** 快照计价路径：与活表路径同构，只是数据源不可变 */
    private TouBillResult computeFromSnapshot(Long siteId, LocalDate onDate,
                                              TariffSnapshotView snap, List<IntervalEnergy> intervals) {
        String mode = snap.mode() == null ? "tou" : snap.mode();
        return switch (mode) {
            case "tou" -> {
                warnCoverageGaps("snapshot site=" + siteId + " date=" + onDate, snap.periods());
                yield new TouTariffEngine().calculate(snap.periods(), intervals);
            }
            case "stepped" -> {
                double totalKwh = intervals.stream().mapToDouble(IntervalEnergy::kwh).sum();
                yield steppedResult("snapshot", snap.steps(), totalKwh);
            }
            case "demand" -> throw new BusinessException(
                    "需量计费方案不支持电度电费分时段拆分, 请改用 tou 方案");
            default -> throw new BusinessException("未知计费模式: " + mode);
        };
    }

    /** 阶梯计价 + 无配置告警（静默 0 元电费是对账黑洞） */
    private TouBillResult steppedResult(String source, List<StepPrice> steps, double totalKwh) {
        if (steps.isEmpty()) {
            log.warn("stepped 费率无阶梯配置, 电费按 0 计: {}", source);
        }
        return new TouBillResult(0.0, totalKwh, 0.0, new SteppedTariffEngine().calculate(steps, totalKwh));
    }

    /**
     * 查站点账期日生效方案：effective_date &le; onDate，取最近一条。
     * <p>复审 G-3：effective_date 为 NULL 视为「长期有效」（恒生效，与前端展示语义一致），
     * 排序 NULLS LAST——同站点既有带日期方案时带日期者按正常生效日竞争。</p>
     *
     * @param siteId 站点ID
     * @param onDate 账期日
     * @return 方案或 null
     */
    public TariffScheme findEffectiveScheme(Long siteId, LocalDate onDate) {
        TariffScheme own = schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, siteId)
                        .and(w -> w.isNull(TariffScheme::getEffectiveDate)
                                .or().le(TariffScheme::getEffectiveDate, onDate))
                        .last("ORDER BY effective_date DESC NULLS LAST LIMIT 1"))
                .stream().findFirst().orElse(null);
        if (own != null) {
            return own;
        }
        // 站点未配置时回退 siteId=0 的默认方案（V2 种子：深圳工业分时电价）
        return schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, 0L)
                        .and(w -> w.isNull(TariffScheme::getEffectiveDate)
                                .or().le(TariffScheme::getEffectiveDate, onDate))
                        .last("ORDER BY effective_date DESC NULLS LAST LIMIT 1"))
                .stream().findFirst().orElse(null);
    }

    /**
     * 查站点当前生效方案（实时口径）。
     *
     * @param siteId 站点ID
     * @return 方案或 null
     */
    public TariffScheme findEffectiveScheme(Long siteId) {
        return findEffectiveScheme(siteId, LocalDate.now());
    }

    /**
     * 账期日明确的需量单价（元/kW·月）：快照优先，回退 tariff_demand 活表；均缺返回 null。
     *
     * <p>解析顺序与 {@link #calculateTou(Long, LocalDate, List)} 一致（快照先行），供收益/需量
     * 展示链与计费链同源取价——活表改价不再影响历史日期的需量测算（复审 B-7 对齐）。
     * 与月需量正式结算 {@code MonthlyDemandService#resolveDemandPrice} 同口径：
     * 无配置返回 null，不使用缺省价兜底。</p>
     *
     * @param siteId 站点ID
     * @param onDate 账期日
     * @return 需量单价或 null（无快照且无 tariff_demand max 配置）
     */
    public java.math.BigDecimal demandPriceForDate(Long siteId, LocalDate onDate) {
        TariffSnapshotView snap = snapshotProvider.stream().findFirst()
                .map(p -> p.findForDate(siteId, onDate)).orElse(null);
        if (snap != null && snap.demandPricePerKw() != null) {
            return snap.demandPricePerKw();
        }
        TariffScheme scheme = findEffectiveScheme(siteId, onDate);
        if (scheme == null) {
            return null;
        }
        List<TariffDemand> rows = demandMapper.selectList(
                new LambdaQueryWrapper<TariffDemand>()
                        .eq(TariffDemand::getSchemeId, scheme.getId())
                        .eq(TariffDemand::getDemandType, "max")
                        .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0).getPricePerKw();
    }
    /**
     * 查账期日生效的 TOU 时段表（仅用于账单链路内切分区间边界，不改对外计算契约）。
     *
     * <p>解析顺序与 {@link #calculateTou(Long, LocalDate, List)} 一致：先不可变快照，缺失回退活表；
     * 非 tou 模式或无方案返回空列表，调用方自行决定是否按日窗口切分。</p>
     *
     * @param siteId 站点ID
     * @param onDate 账期日
     * @return TOU 时段表；空表示无价时段边界
     */
    public List<TariffPeriod> touPeriods(Long siteId, LocalDate onDate) {
        TariffSnapshotView snap = snapshotProvider.stream().findFirst()
                .map(p -> p.findForDate(siteId, onDate)).orElse(null);
        if (snap != null) {
            return "tou".equals(snap.mode()) ? snap.periods() : List.of();
        }
        TariffScheme scheme = findEffectiveScheme(siteId, onDate);
        if (scheme == null || !"tou".equals(scheme.getMode())) {
            return List.of();
        }
        return periodMapper.selectList(
                        new LambdaQueryWrapper<TariffTouPeriod>()
                                .eq(TariffTouPeriod::getSchemeId, scheme.getId())
                                .orderByAsc(TariffTouPeriod::getStartTime))
                .stream()
                .map(p -> new TariffPeriod(p.getPeriodType(), p.getStartTime(), p.getEndTime(), p.getPrice()))
                .toList();
    }

    /**
     * TOU 时段 24 小时覆盖检查：时段表未盖满一天的部分按 0 元漏算电费，留 warn 供对账。
     *
     * <p>覆盖时长按 {@link TariffPeriod#coveredSeconds()} 精确到秒：「到午夜」
     * 的时段（23:59:59 / 24:00 写法）按覆盖到当日最后一刻计，否则会把盖满 24 小时的
     * 时段表误报成「覆盖 1439 分钟」。</p>
     *
     * <p>缺口秒数与覆盖秒数一并打印（折分钟的旧写法会把 1 秒缺口显示成 0 分钟，
     * 对账时看不出缺口有多大）。覆盖判定见 {@link TouCoverage}。</p>
     *
     * <p>时段重叠单独告警：重叠处按「首个命中的时段」计费，后面的时段永远命不中，
     * 但覆盖判定仍会显示「盖满 24h」，运维从缺口上看不出这份配置有错。</p>
     */
    private void warnCoverageGaps(String source, List<TariffPeriod> periods) {
        TouCoverage coverage = TouCoverage.of(periods);
        if (!coverage.fullDay()) {
            log.warn("TOU 时段未覆盖 24h: {} 覆盖 {}s（缺 {}s）, 缺口时段电费按 0 计",
                    source, coverage.coveredSeconds(), coverage.gapSeconds());
        }
        if (coverage.overlapping()) {
            log.warn("TOU 时段重叠: {} 重叠 {}s（重叠区间按首个命中的时段计费，其后时段不生效）",
                    source, coverage.overlapSeconds());
        }
    }
}
