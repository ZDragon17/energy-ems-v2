package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppDispatchMapper;
import com.energy.vpp.mapper.VppSettlementMapper;
import com.energy.vpp.mapper.VppSigningMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;

/**
 * VPP 结算服务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VppSettlementService {

    /** 容量补偿单价：15 元/kW·月 */
    public static final BigDecimal CAPACITY_PRICE_PER_KW = new BigDecimal("15");

    /** 电量补偿单价：0.5 元/kWh */
    public static final BigDecimal ENERGY_PRICE_PER_KWH = new BigDecimal("0.5");

    private final VppSigningMapper vppSigningMapper;
    private final VppDispatchMapper vppDispatchMapper;
    private final VppSettlementMapper vppSettlementMapper;

    /**
     * 对某签约在指定月份做结算。
     *
     * @param signingId 签约ID
     * @param period    结算周期 yyyy-MM；空则取当前月
     * @return 结算记录
     */
    @Transactional
    public VppSettlement settle(Long signingId, String period) {
        VppSigning signing = vppSigningMapper.selectById(signingId);
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        // 结算金额按签约生成：站点必须在可见范围内（防跨站发起结算）
        com.energy.common.context.TenantContext.assertSiteVisible(signing.getSiteId());
        // 已解约（terminated）签约不再产生补偿结算
        if (!"signed".equals(signing.getStatus())) {
            throw new BusinessException("签约状态不可结算: " + signing.getStatus());
        }
        if (period == null || period.isBlank()) {
            period = YearMonth.now().toString();
        } else {
            // 期间格式前置校验（yyyy-MM），避免非法字符串落库成脏结算记录
            try {
                YearMonth.parse(period);
            } catch (Exception e) {
                throw new BusinessException("结算期间格式应为 yyyy-MM: " + period);
            }
        }

        // 结算月份必须与签约有效期 [startDate, endDate] 有交集（P1 修复）：签约 1 月却结算
        // 6 月会凭空产出整月容量补偿。月中起约仍按整月计（容量补偿口径为「元/kW·月」，按天
        // 折算属业务口径变更，须人工确认后另改——此处只拦「无交集」的明确错误）。
        YearMonth settleMonth = YearMonth.parse(period);
        YearMonth startMonth = signing.getStartDate() == null ? null : YearMonth.from(signing.getStartDate());
        YearMonth endMonth = signing.getEndDate() == null ? null : YearMonth.from(signing.getEndDate());
        if (startMonth != null && settleMonth.isBefore(startMonth)
                || endMonth != null && settleMonth.isAfter(endMonth)) {
            throw new BusinessException("结算期间 " + period + " 与签约有效期 ["
                    + signing.getStartDate() + ", " + signing.getEndDate() + "] 无交集，不可结算");
        }

        // 幂等：同签约同周期已有结算记录直接拒绝（DB 侧 V13 唯一索引兜底并发）
        Long dup = vppSettlementMapper.selectCount(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, signingId)
                .eq(VppSettlement::getPeriod, period));
        if (dup != null && dup > 0) {
            throw new BusinessException("该签约 " + period + " 已结算, 不可重复发起");
        }

        // 结算单价随签约走（V14 行级单价）；历史签约无单价时回退旧固定价并留 warn 供对账
        BigDecimal capacityPrice = signing.getCapacityPricePerKw();
        BigDecimal energyPrice = signing.getEnergyPricePerKwh();
        String priceSource = "signing";
        if (capacityPrice == null || energyPrice == null) {
            priceSource = "fallback";
            log.warn("VPP 结算签约缺行级单价, 回退旧固定价 15/0.5 (历史签约兼容): signingId={}, "
                            + "capacityPrice={}, energyPrice={}",
                    signingId, capacityPrice, energyPrice);
        }
        if (capacityPrice == null) {
            capacityPrice = CAPACITY_PRICE_PER_KW;
        }
        if (energyPrice == null) {
            energyPrice = ENERGY_PRICE_PER_KWH;
        }

        BigDecimal capacityComp = signing.getAdjustableKw()
                .multiply(capacityPrice)
                .setScale(2, RoundingMode.HALF_UP);

        List<VppDispatch> dispatches = vppDispatchMapper.selectList(new LambdaQueryWrapper<VppDispatch>()
                .eq(VppDispatch::getSigningId, signingId));
        BigDecimal energyKwh = BigDecimal.ZERO;
        for (VppDispatch d : dispatches) {
            if (d.getDispatchDate() == null) {
                continue;
            }
            String dm = YearMonth.from(d.getDispatchDate()).toString();
            if (!period.equals(dm)) {
                continue;
            }
            energyKwh = energyKwh.add(nz(d.getReductionKw()).multiply(nz(d.getHours())));
        }
        BigDecimal energyComp = energyKwh.multiply(energyPrice)
                .setScale(2, RoundingMode.HALF_UP);

        BigDecimal total = capacityComp.add(energyComp).setScale(2, RoundingMode.HALF_UP);

        // 所用单价落日志供对账（金额对账卡点：结算金额可追溯至单价来源）
        log.info("VPP 结算: signingId={} period={} capacityPrice={} energyPrice={} source={} "
                        + "adjustableKw={} energyKwh={} capacityComp={} energyComp={} total={}",
                signingId, period, capacityPrice, energyPrice, priceSource,
                signing.getAdjustableKw(), energyKwh, capacityComp, energyComp, total);

        VppSettlement s = new VppSettlement();
        s.setSigningId(signingId);
        s.setPeriod(period);
        s.setCapacityCompensation(capacityComp);
        s.setEnergyCompensation(energyComp);
        s.setTotal(total);
        s.setCapacityPriceUsed(capacityPrice);
        s.setEnergyPriceUsed(energyPrice);
        s.setPriceSource(priceSource);
        try {
            vppSettlementMapper.insert(s);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 预检与插入之间被并发结算：唯一索引兜底，输家给业务语义而非裸 500
            throw new BusinessException("该签约 " + period + " 已被并发结算, 请刷新后查看");
        }
        return s;
    }

    /**
     * 按签约查询结算记录；signingId 为空时按当前用户可见站点过滤
     * （站点集合经签约表映射到签约 ID，空集合 fail-closed 返回空）。
     *
     * @param signingId 签约ID
     * @return 记录列表
     */
    public List<VppSettlement> list(Long signingId) {
        LambdaQueryWrapper<VppSettlement> q = new LambdaQueryWrapper<>();
        if (signingId != null) {
            VppSigning signing = vppSigningMapper.selectById(signingId);
            if (signing == null) {
                throw new BusinessException(404, "VPP 签约不存在");
            }
            com.energy.common.context.TenantContext.assertSiteVisible(signing.getSiteId());
            q.eq(VppSettlement::getSigningId, signingId);
        } else {
            java.util.Set<Long> visible = com.energy.common.context.TenantContext.getVisibleSiteIds();
            if (visible != null) {
                if (visible.isEmpty()) {
                    return List.of();
                }
                List<Long> signingIds = vppSigningMapper.selectList(
                                new LambdaQueryWrapper<VppSigning>().in(VppSigning::getSiteId, visible))
                        .stream().map(VppSigning::getId).toList();
                if (signingIds.isEmpty()) {
                    return List.of();
                }
                q.in(VppSettlement::getSigningId, signingIds);
            }
        }
        q.orderByDesc(VppSettlement::getId);
        return vppSettlementMapper.selectList(q);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
