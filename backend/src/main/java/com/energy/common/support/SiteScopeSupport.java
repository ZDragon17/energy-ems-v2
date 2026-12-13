package com.energy.common.support;

import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 超管跨租户下钻支撑：平台概览 → 租户 → 站点。
 *
 * <p>把请求上下文临时切换为指定租户的站点范围（tenantId + 该租户全部站点），
 * 查询结束后恢复原上下文——dashboard / 告警等按 TenantContext 隔离的查询自然落到该租户，
 * 无需为每个查询方法增加租户参数。</p>
 *
 * <p>仅平台超管可用（SUPER_ADMIN）；非超管传 tenantId 直接拒绝（fail-closed：
 * 租户侧用户永远只能看自己租户，下钻参数不是越权通道）。</p>
 */
@Component
@RequiredArgsConstructor
public class SiteScopeSupport {

    private final JdbcTemplate jdbcTemplate;

    public <T> T withTenantSiteScope(Long tenantId, Supplier<T> supplier) {
        if (tenantId == null) {
            return supplier.get();
        }
        if (!TenantContextHolder.isSuperAdmin()) {
            throw new BusinessException(403, "仅平台超管可按租户查看站点");
        }
        Set<Long> sites = jdbcTemplate.query(
                "SELECT id FROM site WHERE tenant_id = ? AND deleted = 0",
                rs -> {
                    Set<Long> s = new HashSet<>();
                    while (rs.next()) {
                        s.add(rs.getLong(1));
                    }
                    return s;
                }, tenantId);
        Long prevTenant = TenantContext.getTenantId();
        Set<Long> prevSites = TenantContext.getVisibleSiteIds();
        try {
            TenantContext.setTenantId(tenantId);
            TenantContext.setVisibleSiteIds(sites);
            return supplier.get();
        } finally {
            TenantContext.setTenantId(prevTenant);
            TenantContext.setVisibleSiteIds(prevSites);
        }
    }
}
