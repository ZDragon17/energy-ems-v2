package com.energy.tariff.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.StepPrice;
import com.energy.tariff.engine.SteppedTariffEngine;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.engine.TouBillResult;
import com.energy.tariff.engine.TouTariffEngine;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffStep;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffStepMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * 费率计算实现：从 DB 装配 {@link TariffPeriod}，按方案 mode 路由计算引擎。
 *
 * <p>账期日口径：历史账单/补算必须走 {@code calculateTou(siteId, onDate, intervals)}
 * —— 按 effective_date &le; onDate 选方案；旧签名仅实时场景使用。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TariffQueryService implements ITariffComputeService {

    private final TariffSchemeMapper schemeMapper;
    private final TariffTouPeriodMapper periodMapper;
    private final TariffStepMapper stepMapper;

    @Override
    public TouBillResult calculateTou(Long siteId, List<IntervalEnergy> intervals) {
        return calculateTou(siteId, LocalDate.now(), intervals);
    }

    @Override
    public TouBillResult calculateTou(Long siteId, LocalDate onDate, List<IntervalEnergy> intervals) {
        TariffScheme scheme = findEffectiveScheme(siteId, onDate);
        if (scheme == null) {
            throw new BusinessException(404, "站点未配置生效费率方案: siteId=" + siteId);
        }
        List<TariffPeriod> periods = periodMapper.selectList(
                        new LambdaQueryWrapper<TariffTouPeriod>()
                                .eq(TariffTouPeriod::getSchemeId, scheme.getId()))
                .stream()
                .map(p -> new TariffPeriod(p.getPeriodType(), p.getStartTime(), p.getEndTime(), p.getPrice()))
                .toList();

        String mode = scheme.getMode() == null ? "tou" : scheme.getMode();
        return switch (mode) {
            case "tou" -> {
                warnCoverageGaps(scheme.getId(), periods);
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
                yield new TouBillResult(0.0, totalKwh, 0.0,
                        new SteppedTariffEngine().calculate(steps, totalKwh));
            }
            case "demand" -> throw new BusinessException(
                    "需量计费方案不支持电度电费分时段拆分, 请改用 tou 方案: scheme=" + scheme.getId());
            default -> throw new BusinessException("未知计费模式: " + mode);
        };
    }

    /**
     * 查站点账期日生效方案：effective_date &le; onDate，取最近一条。
     *
     * @param siteId 站点ID
     * @param onDate 账期日
     * @return 方案或 null
     */
    public TariffScheme findEffectiveScheme(Long siteId, LocalDate onDate) {
        TariffScheme own = schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, siteId)
                        .le(TariffScheme::getEffectiveDate, onDate)
                        .orderByDesc(TariffScheme::getEffectiveDate)
                        .last("LIMIT 1"))
                .stream().findFirst().orElse(null);
        if (own != null) {
            return own;
        }
        // 站点未配置时回退 siteId=0 的默认方案（V2 种子：深圳工业分时电价）
        return schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, 0L)
                        .le(TariffScheme::getEffectiveDate, onDate)
                        .orderByDesc(TariffScheme::getEffectiveDate)
                        .last("LIMIT 1"))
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
     * TOU 时段 24 小时覆盖检查：时段表未盖满一天的部分按 0 元漏算电费，留 warn 供对账。
     */
    private void warnCoverageGaps(Long schemeId, List<TariffPeriod> periods) {
        long coveredMinutes = periods.stream().mapToLong(p -> {
            Duration d = Duration.between(p.start(), p.end());
            return (d.isNegative() ? d.plusHours(24) : d).toMinutes();
        }).sum();
        if (coveredMinutes < 24 * 60L) {
            log.warn("TOU 时段未覆盖 24h: scheme={} 覆盖 {} 分钟, 缺口时段电费按 0 计", schemeId, coveredMinutes);
        }
    }
}
