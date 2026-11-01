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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.List;

/**
 * VPP 结算服务。
 */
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
        if (period == null || period.isBlank()) {
            period = YearMonth.now().toString();
        }

        // 幂等：同签约同周期已有结算记录直接拒绝（DB 侧 V13 唯一索引兜底并发）
        Long dup = vppSettlementMapper.selectCount(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, signingId)
                .eq(VppSettlement::getPeriod, period));
        if (dup != null && dup > 0) {
            throw new BusinessException("该签约 " + period + " 已结算, 不可重复发起");
        }

        BigDecimal capacityComp = signing.getAdjustableKw()
                .multiply(CAPACITY_PRICE_PER_KW)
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
        BigDecimal energyComp = energyKwh.multiply(ENERGY_PRICE_PER_KWH)
                .setScale(2, RoundingMode.HALF_UP);

        BigDecimal total = capacityComp.add(energyComp).setScale(2, RoundingMode.HALF_UP);

        VppSettlement s = new VppSettlement();
        s.setSigningId(signingId);
        s.setPeriod(period);
        s.setCapacityCompensation(capacityComp);
        s.setEnergyCompensation(energyComp);
        s.setTotal(total);
        try {
            vppSettlementMapper.insert(s);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 预检与插入之间被并发结算：唯一索引兜底，输家给业务语义而非裸 500
            throw new BusinessException("该签约 " + period + " 已被并发结算, 请刷新后查看");
        }
        return s;
    }

    /**
     * 按签约查询结算记录。
     *
     * @param signingId 签约ID
     * @return 记录列表
     */
    public List<VppSettlement> list(Long signingId) {
        LambdaQueryWrapper<VppSettlement> q = new LambdaQueryWrapper<>();
        if (signingId != null) {
            q.eq(VppSettlement::getSigningId, signingId);
        }
        q.orderByDesc(VppSettlement::getId);
        return vppSettlementMapper.selectList(q);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
