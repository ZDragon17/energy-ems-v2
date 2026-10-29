package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.system.dto.WhiteLabelUpdateReq;
import com.energy.system.dto.WhiteLabelVO;
import com.energy.system.entity.SysWhiteLabel;
import com.energy.system.mapper.SysWhiteLabelMapper;
import com.energy.system.service.ISysWhiteLabelService;
import org.springframework.stereotype.Service;

/**
 * 白标配置服务实现：每租户一行。
 */
@Service
public class SysWhiteLabelServiceImpl extends ServiceImpl<SysWhiteLabelMapper, SysWhiteLabel>
        implements ISysWhiteLabelService {

    /** 系统名称默认值（与库表默认值一致） */
    private static final String DEFAULT_SYSTEM_NAME = "工商业能源管理系统";

    /**
     * {@inheritDoc}
     */
    @Override
    public WhiteLabelVO getByTenant(Long tenantId) {
        SysWhiteLabel entity = find(tenantId);
        WhiteLabelVO vo = new WhiteLabelVO();
        if (entity == null) {
            vo.setSystemName(DEFAULT_SYSTEM_NAME);
            return vo;
        }
        vo.setSystemName(entity.getSystemName());
        vo.setLogoUrl(entity.getLogoUrl());
        vo.setLoginBgUrl(entity.getLoginBgUrl());
        vo.setFaviconUrl(entity.getFaviconUrl());
        return vo;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void update(WhiteLabelUpdateReq req, Long tenantId) {
        SysWhiteLabel entity = find(tenantId);
        if (entity == null) {
            entity = new SysWhiteLabel();
            entity.setTenantId(tenantId);
            applyUpdate(entity, req);
            baseMapper.insert(entity);
        } else {
            applyUpdate(entity, req);
            baseMapper.updateById(entity);
        }
    }

    /**
     * 按租户查询单行配置。
     *
     * @param tenantId 租户ID
     * @return 实体，可能为 null
     */
    private SysWhiteLabel find(Long tenantId) {
        LambdaQueryWrapper<SysWhiteLabel> qw = new LambdaQueryWrapper<>();
        qw.eq(SysWhiteLabel::getTenantId, tenantId);
        return baseMapper.selectOne(qw);
    }

    /**
     * 把请求字段写入实体。
     *
     * @param entity 实体
     * @param req    请求
     */
    private void applyUpdate(SysWhiteLabel entity, WhiteLabelUpdateReq req) {
        entity.setSystemName(req.getSystemName());
        entity.setLogoUrl(req.getLogoUrl());
        entity.setLoginBgUrl(req.getLoginBgUrl());
        entity.setFaviconUrl(req.getFaviconUrl());
    }
}
