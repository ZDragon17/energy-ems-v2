package com.energy.tariff.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.engine.TouBillResult;
import com.energy.tariff.engine.TouTariffEngine;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * 费率计算实现：从 DB 装配 {@link TariffPeriod}，调用 {@link TouTariffEngine}。
 */
@Service
@RequiredArgsConstructor
public class TariffQueryService implements ITariffComputeService {

    private final TariffSchemeMapper schemeMapper;
    private final TariffTouPeriodMapper periodMapper;

    @Override
    public TouBillResult calculateTou(Long siteId, List<IntervalEnergy> intervals) {
        TariffScheme scheme = findEffectiveScheme(siteId);
        if (scheme == null) {
            throw new BusinessException(404, "站点未配置生效费率方案: siteId=" + siteId);
        }
        List<TariffPeriod> periods = periodMapper.selectList(
                        new LambdaQueryWrapper<TariffTouPeriod>()
                                .eq(TariffTouPeriod::getSchemeId, scheme.getId()))
                .stream()
                .map(p -> new TariffPeriod(p.getPeriodType(), p.getStartTime(), p.getEndTime(), p.getPrice()))
                .toList();
        return new TouTariffEngine().calculate(periods, intervals);
    }

    /**
     * 查站点当前生效方案：effective_date &le; 今天，取最近一条。
     *
     * @param siteId 站点ID
     * @return 方案或 null
     */
    public TariffScheme findEffectiveScheme(Long siteId) {
        TariffScheme own = schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, siteId)
                        .le(TariffScheme::getEffectiveDate, LocalDate.now())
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
                        .le(TariffScheme::getEffectiveDate, LocalDate.now())
                        .orderByDesc(TariffScheme::getEffectiveDate)
                        .last("LIMIT 1"))
                .stream().findFirst().orElse(null);
    }
}
