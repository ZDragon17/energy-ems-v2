package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.DispatchRequest;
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
import java.time.LocalDate;
import java.time.YearMonth;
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
    private final VppSettlementMapper vppSettlementMapper;
    /** 单次调度响应时长上限：24 小时（与需求响应时长口径一致） */
    private static final BigDecimal MAX_DISPATCH_HOURS = new BigDecimal("24");

    /**
     * 录入调度记录。
     *
     * <p>与结算/修订共用父签约行锁串行化；若该月已有 current 结算则 409，
     * 不允许"补录成功但不入凭据"——必须走显式结算更正。</p>
     *
     * @param req 请求
     * @return 记录
     */
    @Transactional
    public VppDispatch create(DispatchRequest req) {
        if (req.getSigningId() == null || req.getDispatchDate() == null
                || req.getReductionKw() == null || req.getHours() == null) {
            throw new BusinessException("signingId / dispatchDate / reductionKw / hours 不能为空");
        }
        // 父签约行锁：同签约上的结算/补录/修订串行，避免检查与写入之间被并发结算插入
        VppSigning signing = vppSigningMapper.selectForUpdate(req.getSigningId());
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        TenantContext.assertSiteVisible(signing.getSiteId());
        // 状态白名单与结算入口同口径：任意非法状态签约可补录却永不可结算，形成悬空路径
        if (!"signed".equals(signing.getStatus())
                && !"terminated".equals(signing.getStatus())) {
            throw new BusinessException(409, "签约状态不可补录调度: " + signing.getStatus());
        }
        // 历史 terminated 缺生效日：有效区间无法判定，仅可查询历史，禁止补录
        if ("terminated".equals(signing.getStatus())
                && signing.getTerminationEffectiveDate() == null) {
            throw new BusinessException(409,
                    "该签约为历史终止且未登记生效日，有效区间无法判定，禁止补录");
        }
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
        // 调度日期须落在签约有效区间 [startDate, min(endDate, 解约生效日-1)]
        LocalDate date = req.getDispatchDate();
        LocalDate effectiveEnd = effectiveEnd(signing);
        if (signing.getStartDate() != null && date.isBefore(signing.getStartDate())
                || effectiveEnd != null && date.isAfter(effectiveEnd)) {
            throw new BusinessException(400, "dispatchDate 不在签约有效期内: "
                    + signing.getStartDate() + " ~ " + effectiveEnd);
        }
        // 已结算月份拒绝普通补录：金额凭据已生成，修改必须走显式更正
        String period = YearMonth.from(date).toString();
        Long settled = vppSettlementMapper.selectCount(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, req.getSigningId())
                .eq(VppSettlement::getPeriod, period)
                .eq(VppSettlement::getLifecycle, VppSettlementService.LIFECYCLE_CURRENT));
        if (settled != null && settled > 0) {
            throw new BusinessException(409, "该签约 " + period
                    + " 已结算, 禁止普通补录; 如需修订请走 POST /api/vpp/settlements/{id}/corrections");
        }
        VppDispatch d = new VppDispatch();
        d.setSigningId(req.getSigningId());
        d.setDispatchDate(req.getDispatchDate());
        d.setReductionKw(req.getReductionKw());
        d.setHours(req.getHours());
        d.setRemark(req.getRemark());
        d.setVoided(false);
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

    /** 签约最后有效日：min(endDate, 解约生效日-1)；未解约时用 endDate。 */
    private static LocalDate effectiveEnd(VppSigning signing) {
        LocalDate end = signing.getEndDate();
        LocalDate terminated = signing.getTerminationEffectiveDate();
        if (terminated == null) {
            return end;
        }
        LocalDate lastValid = terminated.minusDays(1);
        return end == null || lastValid.isBefore(end) ? lastValid : end;
    }
}
