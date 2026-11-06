package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.DispatchRequest;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppDispatchMapper;
import com.energy.vpp.mapper.VppSigningMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * VPP 调度服务。
 */
@Service
@RequiredArgsConstructor
public class VppDispatchService {

    private final VppDispatchMapper vppDispatchMapper;
    private final VppSigningMapper vppSigningMapper;
    /** 单次调度响应时长上限：24 小时（与需求响应时长口径一致） */
    private static final BigDecimal MAX_DISPATCH_HOURS = new BigDecimal("24");

    /**
     * 录入调度记录。
     *
     * @param req 请求
     * @return 记录
     */
    public VppDispatch create(DispatchRequest req) {
        if (req.getSigningId() == null || req.getDispatchDate() == null
                || req.getReductionKw() == null || req.getHours() == null) {
            throw new BusinessException("signingId / dispatchDate / reductionKw / hours 不能为空");
        }
        // 调度记录是结算补偿的直接输入：签约必须存在且站点可见（防注入虚假削减量）
        VppSigning signing = vppSigningMapper.selectById(req.getSigningId());
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        TenantContext.assertSiteVisible(signing.getSiteId());
        // 削减量是结算补偿的直接输入：必须为正且不超过签约可调容量
        if (req.getReductionKw().signum() <= 0) {
            throw new BusinessException("reductionKw 必须 > 0");
        }
        if (signing.getAdjustableKw() != null
                && req.getReductionKw().compareTo(signing.getAdjustableKw()) > 0) {
            throw new BusinessException("reductionKw 超过签约可调容量: "
                    + signing.getAdjustableKw() + " kW");
        }
        // 响应时长直接乘入电量补偿：必须 > 0 且不超过单次调度上限 24h
        if (req.getHours().signum() <= 0) {
            throw new BusinessException("hours 必须 > 0");
        }
        if (req.getHours().compareTo(MAX_DISPATCH_HOURS) > 0) {
            throw new BusinessException("hours 不能超过 " + MAX_DISPATCH_HOURS + " 小时");
        }
        // 调度日期须落在签约期内
        LocalDate date = req.getDispatchDate();
        if (signing.getStartDate() != null && date.isBefore(signing.getStartDate())
                || signing.getEndDate() != null && date.isAfter(signing.getEndDate())) {
            throw new BusinessException("dispatchDate 不在签约期内: "
                    + signing.getStartDate() + " ~ " + signing.getEndDate());
        }
        VppDispatch d = new VppDispatch();
        d.setSigningId(req.getSigningId());
        d.setDispatchDate(req.getDispatchDate());
        d.setReductionKw(req.getReductionKw());
        d.setHours(req.getHours());
        d.setRemark(req.getRemark());
        vppDispatchMapper.insert(d);
        return d;
    }

    /**
     * 按签约查询调度记录；signingId 为空时按当前用户可见站点过滤
     * （站点集合经签约表映射到签约 ID，空集合 fail-closed 返回空）。
     *
     * @param signingId 签约ID
     * @return 记录列表
     */
    public List<VppDispatch> list(Long signingId) {
        LambdaQueryWrapper<VppDispatch> q = new LambdaQueryWrapper<>();
        if (signingId != null) {
            VppSigning signing = vppSigningMapper.selectById(signingId);
            if (signing == null) {
                throw new BusinessException(404, "VPP 签约不存在");
            }
            TenantContext.assertSiteVisible(signing.getSiteId());
            q.eq(VppDispatch::getSigningId, signingId);
        } else {
            Set<Long> visible = TenantContext.getVisibleSiteIds();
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
                q.in(VppDispatch::getSigningId, signingIds);
            }
        }
        q.orderByDesc(VppDispatch::getDispatchDate);
        return vppDispatchMapper.selectList(q);
    }
}
