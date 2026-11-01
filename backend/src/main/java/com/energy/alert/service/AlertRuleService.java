package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.dto.AlertRuleRequest;
import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRuleMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 告警规则服务。
 */
@Service
@RequiredArgsConstructor
public class AlertRuleService {

    private final AlertRuleMapper alertRuleMapper;

    /**
     * 创建规则。
     *
     * @param req 请求
     * @return 新规则
     */
    public AlertRule create(AlertRuleRequest req) {
        validate(req);
        // 告警阈值是设备安全面：站点必须可见，防跨站写规则
        TenantContext.assertSiteVisible(req.getSiteId());
        AlertRule r = new AlertRule();
        apply(r, req);
        r.setTenantId(currentTenantId());
        alertRuleMapper.insert(r);
        return r;
    }

    /**
     * 更新规则。
     *
     * @param id  规则ID
     * @param req 请求
     * @return 更新后规则
     */
    public AlertRule update(Long id, AlertRuleRequest req) {
        AlertRule r = alertRuleMapper.selectById(id);
        if (r == null) {
            throw new BusinessException(404, "规则不存在");
        }
        // 旧值防行枚举；新值防"改挂他站点"绕过（与 VppSigningService 同族修复）
        TenantContext.assertSiteVisible(r.getSiteId());
        if (req.getSiteId() != null) {
            TenantContext.assertSiteVisible(req.getSiteId());
        }
        apply(r, req);
        alertRuleMapper.updateById(r);
        return r;
    }

    /**
     * 删除规则。
     *
     * @param id 规则ID
     */
    public void delete(Long id) {
        AlertRule r = alertRuleMapper.selectById(id);
        if (r == null) {
            throw new BusinessException(404, "规则不存在");
        }
        TenantContext.assertSiteVisible(r.getSiteId());
        alertRuleMapper.deleteById(id);
    }

    /**
     * 列表查询。
     *
     * @param siteId 站点ID
     * @return 规则列表
     */
    public List<AlertRule> list(Long siteId) {
        LambdaQueryWrapper<AlertRule> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            q.eq(AlertRule::getSiteId, siteId);
        }
        q.orderByDesc(AlertRule::getId);
        return alertRuleMapper.selectList(q);
    }

    private void validate(AlertRuleRequest req) {
        if (req.getMetric() == null || req.getThreshold() == null) {
            throw new BusinessException("metric / threshold 不能为空");
        }
    }

    private void apply(AlertRule r, AlertRuleRequest req) {
        r.setSiteId(req.getSiteId());
        r.setDeviceId(req.getDeviceId());
        r.setMetric(req.getMetric());
        r.setOp(req.getOp());
        r.setThreshold(req.getThreshold());
        r.setLevel(req.getLevel());
        r.setMessageTpl(req.getMessageTpl());
        r.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
