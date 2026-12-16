package com.energy.site.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.energy.site.dto.SiteSaveReq;
import com.energy.site.dto.SiteVO;
import com.energy.site.entity.Site;

import java.util.List;

/**
 * 站点服务：含站点级数据隔离。
 */
public interface ISiteService extends IService<Site> {

    /**
     * 分页查询站点（只返回当前用户可见的站点）。
     *
     * @param userId   当前登录用户ID
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param name     站点名称模糊匹配，可空
     * @param type     站点类型精确匹配，可空
     * @param tenantId 租户精确过滤，可空；非超管忽略（恒为会话租户）
     * @return 分页结果
     */
    Page<SiteVO> pageVisibleSites(Long userId, int pageNum, int pageSize, String name, String type, Long tenantId);

    /** 查询当前会话可见的单个站点。 */
    SiteVO getVisibleSite(Long id);

    /**
     * 查询用户可见的站点ID集合。
     *
     * @param userId 用户ID
     * @return 站点ID列表；返回 null 表示超管（可见全部）；返回空列表表示一个站点都不可见
     */
    List<Long> getVisibleSiteIds(Long userId);

    /**
     * 新增或修改站点。
     *
     * @param req 站点信息
     * @return 站点ID（新增为新生成的 ID，修改为原 ID）；同租户站点名重复抛 409
     */
    Long saveSite(SiteSaveReq req);

    /**
     * 逻辑删除站点。
     *
     * @param id 站点ID
     */
    void deleteSite(Long id);
}
