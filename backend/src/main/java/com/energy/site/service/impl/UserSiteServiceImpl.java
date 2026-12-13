package com.energy.site.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.site.entity.Site;
import com.energy.site.entity.UserSite;
import com.energy.site.mapper.SiteMapper;
import com.energy.site.mapper.UserSiteMapper;
import com.energy.site.service.IUserSiteService;
import com.energy.system.entity.SysUser;
import com.energy.system.mapper.SysUserMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户-站点绑定服务实现。
 *
 * <p>绑定即数据可见范围，开放给租户自服务（org 域）后须做租户作用域校验：
 * 非超管（会话已带租户）只能操作本租户的用户与本租户的站点，防租户 A 管理员
 * 绑定/探查租户 B 用户的横向越权；超管（全视角）豁免。</p>
 */
@Service
public class UserSiteServiceImpl extends ServiceImpl<UserSiteMapper, UserSite> implements IUserSiteService {

    @Resource
    private SysUserMapper userMapper;

    @Resource
    private SiteMapper siteMapper;
 
    @Resource
    private com.energy.common.security.SessionRevocationService sessionRevocation;
    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void bind(Long userId, List<Long> siteIds) {
        ensureScoped(userId, siteIds);
        // 事务提交后再失效目标用户全部会话：回滚不误踢，提交后旧 token 均不可见新集合
        sessionRevocation.revokeUserAfterCommit(userId);
        LambdaQueryWrapper<UserSite> qw = new LambdaQueryWrapper<>();
        qw.eq(UserSite::getUserId, userId);
        baseMapper.delete(qw);

        if (siteIds == null || siteIds.isEmpty()) {
            return;
        }
        try {
            for (Long siteId : siteIds) {
                UserSite link = new UserSite();
                link.setUserId(userId);
                link.setSiteId(siteId);
                baseMapper.insert(link);
            }
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发全量替换同用户（R161 实证）：delete+insert 的竞窗会撞 UNIQUE(user_id, site_id)
            // → 500。语义上「并发绑定同一集合」终态一致，转 409 请刷新重试
            throw new BusinessException(409, "站点绑定正在被其他人修改，请刷新后重试");
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Long> getSiteIds(Long userId) {
        ensureScopedUser(userId);
        LambdaQueryWrapper<UserSite> qw = new LambdaQueryWrapper<>();
        qw.eq(UserSite::getUserId, userId);
        List<UserSite> links = baseMapper.selectList(qw);
        List<Long> ids = new ArrayList<>();
        for (UserSite link : links) {
            ids.add(link.getSiteId());
        }
        return ids;
    }

    /** 租户作用域校验（绑定：用户与站点都必须属于当前会话租户；超管豁免）。 */
    private void ensureScoped(Long userId, List<Long> siteIds) {
        if (!TenantContextHolder.isTenantScoped()) {
            return;
        }
        Long tid = TenantContext.getTenantId();
        SysUser u = userMapper.selectById(userId);
        if (u == null || !tid.equals(u.getTenantId())) {
            throw new BusinessException(403, "无权操作其他租户的用户");
        }
        if (siteIds != null) {
            for (Long sid : siteIds) {
                Site s = siteMapper.selectById(sid);
                if (s == null || !tid.equals(s.getTenantId())) {
                    throw new BusinessException(403, "站点不属于当前租户");
                }
            }
        }
    }

    /** 租户作用域校验（查询：目标用户必须属于当前会话租户；超管豁免）。 */
    private void ensureScopedUser(Long userId) {
        if (!TenantContextHolder.isTenantScoped()) {
            return;
        }
        Long tid = TenantContext.getTenantId();
        SysUser u = userMapper.selectById(userId);
        if (u == null || !tid.equals(u.getTenantId())) {
            throw new BusinessException(403, "无权查看其他租户的用户站点");
        }
    }
}
