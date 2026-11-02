package com.energy.site.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.exception.BusinessException;
import com.energy.site.dto.SiteSaveReq;
import com.energy.site.dto.SiteVO;
import com.energy.site.entity.Site;
import com.energy.site.entity.UserSite;
import com.energy.site.mapper.SiteMapper;
import com.energy.site.mapper.UserSiteMapper;
import com.energy.site.service.ISiteService;
import com.energy.system.entity.SysUser;
import com.energy.system.mapper.SysUserMapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 站点服务实现。
 *
 * <p>数据隔离：admin（username=admin）可见全部站点；其余用户仅可见 user_site 中绑定的站点。</p>
 */
@Service
public class SiteServiceImpl extends ServiceImpl<SiteMapper, Site> implements ISiteService {

    private final UserSiteMapper userSiteMapper;
    private final SysUserMapper sysUserMapper;

    /** 超管登录名 */
    private static final String ADMIN_USERNAME = "admin";

    /**
     * 构造注入绑定 Mapper 与用户 Mapper（用于识别超管）。
     *
     * @param userSiteMapper 用户站点绑定 Mapper
     * @param sysUserMapper  系统用户 Mapper
     */
    public SiteServiceImpl(UserSiteMapper userSiteMapper, SysUserMapper sysUserMapper) {
        this.userSiteMapper = userSiteMapper;
        this.sysUserMapper = sysUserMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Long> getVisibleSiteIds(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user != null && ADMIN_USERNAME.equals(user.getUsername())) {
            return null;
        }
        LambdaQueryWrapper<UserSite> qw = new LambdaQueryWrapper<>();
        qw.eq(UserSite::getUserId, userId);
        List<Long> ids = new ArrayList<>();
        for (UserSite link : userSiteMapper.selectList(qw)) {
            ids.add(link.getSiteId());
        }
        return ids;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page<SiteVO> pageVisibleSites(Long userId, int pageNum, int pageSize, String name, String type) {
        LambdaQueryWrapper<Site> qw = new LambdaQueryWrapper<>();
        qw.like(StringUtils.hasText(name), Site::getName, name);
        qw.eq(StringUtils.hasText(type), Site::getType, type);
        List<Long> visible = getVisibleSiteIds(userId);
        if (visible != null) {
            // null=超管可见全部；空集合=什么都看不到（用不可能的 -1 兜底）
            qw.in(Site::getId, visible.isEmpty() ? List.of(-1L) : visible);
        }
        qw.orderByDesc(Site::getId);
        Page<Site> page = page(new Page<>(pageNum, pageSize), qw);
        Page<SiteVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toVO).toList());
        return result;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void saveSite(SiteSaveReq req) {
        Site site = new Site();
        site.setId(req.getId());
        site.setName(req.getName());
        site.setType(req.getType());
        site.setAddress(req.getAddress());
        site.setCapacityKw(req.getCapacityKw());
        site.setTransformerKva(req.getTransformerKva());
        // 台账三字段：updateById 跳过 null，未传即保持原值，避免前端旧表单误抹已配置数据
        site.setInitialInvestment(req.getInitialInvestment());
        site.setPvCapacityKw(req.getPvCapacityKw());
        site.setStoragePowerKw(req.getStoragePowerKw());
        site.setStatus(req.getStatus() == null ? 1 : req.getStatus());
        if (req.getId() == null) {
            baseMapper.insert(site);
        } else {
            if (baseMapper.selectById(req.getId()) == null) {
                throw new BusinessException("站点不存在");
            }
            baseMapper.updateById(site);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void deleteSite(Long id) {
        baseMapper.deleteById(id);
    }

    /**
     * 实体转 VO。
     *
     * @param site 站点实体
     * @return VO
     */
    private SiteVO toVO(Site site) {
        SiteVO vo = new SiteVO();
        vo.setId(site.getId());
        vo.setName(site.getName());
        vo.setType(site.getType());
        vo.setAddress(site.getAddress());
        vo.setCapacityKw(site.getCapacityKw());
        vo.setTransformerKva(site.getTransformerKva());
        vo.setInitialInvestment(site.getInitialInvestment());
        vo.setPvCapacityKw(site.getPvCapacityKw());
        vo.setStoragePowerKw(site.getStoragePowerKw());
        vo.setStatus(site.getStatus());
        vo.setCreateTime(site.getCreateTime());
        return vo;
    }
}
