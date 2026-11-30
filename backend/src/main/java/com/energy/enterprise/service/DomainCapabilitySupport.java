package com.energy.enterprise.service;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 领域能力服务的共用守卫。
 *
 * <p>集中租户与站点归属校验，避免每个服务各写一份导致口径漂移：
 * 站点必须属于当前租户，且当前用户对该站点可见。</p>
 */
@RequiredArgsConstructor
@Component
public class DomainCapabilitySupport {

    private final SiteMapper siteMapper;

    /** 当前租户ID。 */
    public Long currentTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new BusinessException(403, "缺少租户上下文");
        }
        return tenantId;
    }

    /** 校验站点归属当前租户且当前用户可见。 */
    public Long requireSiteOwned(Long siteId) {
        if (siteId == null) {
            throw new BusinessException("必须指定站点");
        }
        try {
            TenantContext.requireSiteVisible(siteId);
        } catch (SecurityException e) {
            throw new BusinessException(403, e.getMessage());
        }
        Site site = siteMapper.selectById(siteId);
        // 平台超管跨租户（与账单/站点等既有平台语义一致）：此时归属校验交给行级过滤旁路后的
        // 站点本身承担，平台侧可管理各租户的领域模型。
        boolean crossTenant = TenantContext.isCrossTenant();
        if (site == null || (!crossTenant && !site.getTenantId().equals(currentTenantId()))) {
            throw new BusinessException(403, "无权访问站点: " + siteId);
        }
        return siteId;
    }
}
