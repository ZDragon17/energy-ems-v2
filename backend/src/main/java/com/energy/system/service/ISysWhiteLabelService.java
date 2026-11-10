package com.energy.system.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.energy.system.dto.WhiteLabelUpdateReq;
import com.energy.system.dto.WhiteLabelVO;
import com.energy.system.entity.SysWhiteLabel;

/**
 * 白标配置服务：每租户一行。
 */
public interface ISysWhiteLabelService extends IService<SysWhiteLabel> {

    /**
     * 查询指定租户的白标配置；不存在时返回系统默认值。
     *
     * @param tenantId 租户ID
     * @return 白标配置
     */
    WhiteLabelVO getByTenant(Long tenantId);

    /**
     * 修改指定租户的白标配置。
     *
     * @param req      新配置
     * @param tenantId 租户ID
     */
    void update(WhiteLabelUpdateReq req, Long tenantId);
}
