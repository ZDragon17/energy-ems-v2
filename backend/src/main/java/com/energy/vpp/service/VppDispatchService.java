package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.DispatchRequest;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.mapper.VppDispatchMapper;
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
