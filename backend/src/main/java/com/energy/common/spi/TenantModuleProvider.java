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
     * @return 已启用模块编码集合（如 dashboard/storage/vpp），无记录返回空集，不返回 null
     */
    Set<String> enabledModules(Long tenantId);
}
