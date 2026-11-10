package com.energy.common.spi;

import java.util.Set;

/**
 * 租户开通模块查询 SPI：供 common 层模块拦截器使用。
 *
 * <p>接口放 common（汇点模块），实现在 system（tenant_module 表归属方）：
 * 拦截器若直接依赖 system 的 Mapper 会新增 common→system 依赖边，被 ArchUnit 冻结守护判为新增环。</p>
 */
public interface TenantModuleProvider {

    /**
     * 查询租户已启用的模块编码。
     *
     * @param tenantId 租户ID
     * @return 已启用且在有效期内的模块编码集合（如 dashboard/storage/vpp），无记录返回空集，不返回 null。
     *         付费积木授权过期视为未开通（不在此集合中）
     */
    Set<String> enabledModules(Long tenantId);

    /**
     * 查询租户「曾开通但授权已过期」的付费模块编码（用于 403 文案区分「未开通」与「已过期，请续费」）。
     *
     * @param tenantId 租户ID
     * @return 已过期模块编码集合，无则空集，不返回 null
     */
    default Set<String> expiredModules(Long tenantId) {
        return Set.of();
    }

    /**
     * 授权变更后失效缓存，使下次查询读到最新状态（立即生效，不等 TTL）。
     *
     * @param tenantId 租户ID
     */
    default void invalidate(Long tenantId) {
    }
}
