package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.SigningRequest;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppSigningMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * VPP 签约服务。
 */
@Service
@RequiredArgsConstructor
public class VppSigningService {

    private final VppSigningMapper vppSigningMapper;

    /**
     * 创建签约。
     *
     * @param req 请求
     * @return 签约
     */
    public VppSigning create(SigningRequest req) {
        if (req.getSiteId() == null || req.getAdjustableKw() == null) {
            throw new BusinessException("siteId / adjustableKw 不能为空");
        }
        // 可调容量直接驱动结算金额：必须 > 0，否则会结算出负数补偿
        if (req.getAdjustableKw().signum() <= 0) {
            throw new BusinessException("adjustableKw 必须 > 0");
        }
        // 可调容量直接驱动结算金额，站点必须在对端可见范围内
        TenantContext.assertSiteVisible(req.getSiteId());
        VppSigning s = new VppSigning();
        s.setTenantId(currentTenantId());
        s.setSiteId(req.getSiteId());
        s.setAdjustableKw(req.getAdjustableKw());
        s.setCapacityPricePerKw(req.getCapacityPricePerKw());
        s.setEnergyPricePerKwh(req.getEnergyPricePerKwh());
        s.setStartDate(req.getStartDate());
        s.setEndDate(req.getEndDate());
        s.setStatus(req.getStatus() == null ? "signed" : req.getStatus());
        vppSigningMapper.insert(s);
        return s;
    }

    /**
     * 更新签约。
     *
     * @param id  签约ID
     * @param req 请求
     * @return 签约
     */
    public VppSigning update(Long id, SigningRequest req) {
        VppSigning s = mustGet(id);
        // 旧值校验防行枚举；新值校验防"改挂他租户站点"绕过（复审验证轮 P1）
        TenantContext.assertSiteVisible(s.getSiteId());
        if (req.getSiteId() != null) {
            TenantContext.assertSiteVisible(req.getSiteId());
        }
        s.setSiteId(req.getSiteId());
        // 可调容量直接驱动结算金额：显式传入时必须 > 0（与创建同款兜底）
        if (req.getAdjustableKw() != null && req.getAdjustableKw().signum() <= 0) {
            throw new BusinessException("adjustableKw 必须 > 0");
        }
        s.setAdjustableKw(req.getAdjustableKw());
        // 单价为可选字段：仅显式传入才覆盖，防止前端接入前一次无单价 update 抹掉已有签约价
        if (req.getCapacityPricePerKw() != null) {
            s.setCapacityPricePerKw(req.getCapacityPricePerKw());
        }
        if (req.getEnergyPricePerKwh() != null) {
            s.setEnergyPricePerKwh(req.getEnergyPricePerKwh());
        }
        s.setStartDate(req.getStartDate());
        s.setEndDate(req.getEndDate());
        if (req.getStatus() != null) {
            s.setStatus(req.getStatus());
        }
        vppSigningMapper.updateById(s);
        return s;
    }

    /**
     * 删除签约。
     *
     * @param id 签约ID
     */
    public void delete(Long id) {
        VppSigning s = mustGet(id);
        TenantContext.assertSiteVisible(s.getSiteId());
        vppSigningMapper.deleteById(id);
    }

    /**
     * 列表查询。
     *
     * <p>站点可见性（与 dispatch/settlement list 同款 fail-closed）：
     * 显式 siteId 须可见（否则 403）；不传 siteId 时按可见站点集合过滤，
     * 空集合（已设置但未绑定站点）返回空而非全量。</p>
     *
     * @param siteId 站点ID，可空
     * @return 签约列表
     */
    public List<VppSigning> list(Long siteId) {
        LambdaQueryWrapper<VppSigning> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            TenantContext.assertSiteVisible(siteId);
            q.eq(VppSigning::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                if (visible.isEmpty()) {
                    return List.of();
                }
                q.in(VppSigning::getSiteId, visible);
            }
        }
        q.orderByDesc(VppSigning::getId);
        return vppSigningMapper.selectList(q);
    }

    /**
     * 按ID查询（站点必须在可见范围内）。
     *
     * @param id 签约ID
     * @return 签约
     */
    public VppSigning get(Long id) {
        VppSigning s = mustGet(id);
        TenantContext.assertSiteVisible(s.getSiteId());
        return s;
    }

    private VppSigning mustGet(Long id) {
        VppSigning s = vppSigningMapper.selectById(id);
        if (s == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        return s;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
