package com.energy.common.spi;

import java.util.List;

/**
 * 用户可见站点查询 SPI：供 system 层登录流程使用。
 *
 * <p>接口放 common（汇点模块），实现在 site（user_site 绑定关系归属方）：
 * system 的 AuthServiceImpl 若直接依赖 site 的服务会新增 system→site 依赖边，
 * 与 site→system（SiteServiceImpl→SysUserMapper、@OpLog）构成模块环，
 * 被 ArchUnit 冻结守护判为违规。与 {@link TenantModuleProvider} 同一解法先例。</p>
 */
public interface VisibleSitesProvider {

    /**
     * 查询用户可见站点集合（user_site 绑定关系）。
     *
     * @param userId 用户ID
     * @return 可见站点ID列表；null=超管（全部可见，与会话存储语义一致）
     */
    List<Long> visibleSiteIds(Long userId);
}
