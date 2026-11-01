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

import java.util.List;

/**
 * VPP 调度服务。
 */
@Service
@RequiredArgsConstructor
public class VppDispatchService {

    private final VppDispatchMapper vppDispatchMapper;
    private final VppSigningMapper vppSigningMapper;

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
     * 按签约查询调度记录。
     *
     * @param signingId 签约ID
     * @return 记录列表
     */
    public List<VppDispatch> list(Long signingId) {
        LambdaQueryWrapper<VppDispatch> q = new LambdaQueryWrapper<>();
        if (signingId != null) {
            q.eq(VppDispatch::getSigningId, signingId);
        }
        q.orderByDesc(VppDispatch::getDispatchDate);
        return vppDispatchMapper.selectList(q);
    }
}
