package com.energy.site.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.energy.site.entity.UserSite;

import java.util.List;

/**
 * 用户-站点绑定服务。
 */
public interface IUserSiteService extends IService<UserSite> {

    /**
     * 全量覆盖用户的站点绑定。
     *
     * @param userId  用户ID
     * @param siteIds 站点ID列表
     */
    void bind(Long userId, List<Long> siteIds);

    /**
     * 查询用户已绑定的站点ID列表。
     *
     * @param userId 用户ID
     * @return 站点ID列表
     */
    List<Long> getSiteIds(Long userId);
}
