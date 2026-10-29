package com.energy.site.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.site.entity.UserSite;
import com.energy.site.mapper.UserSiteMapper;
import com.energy.site.service.IUserSiteService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 用户-站点绑定服务实现。
 */
@Service
public class UserSiteServiceImpl extends ServiceImpl<UserSiteMapper, UserSite> implements IUserSiteService {

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void bind(Long userId, List<Long> siteIds) {
        LambdaQueryWrapper<UserSite> qw = new LambdaQueryWrapper<>();
        qw.eq(UserSite::getUserId, userId);
        baseMapper.delete(qw);

        if (siteIds == null || siteIds.isEmpty()) {
            return;
        }
        for (Long siteId : siteIds) {
            UserSite link = new UserSite();
            link.setUserId(userId);
            link.setSiteId(siteId);
            baseMapper.insert(link);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Long> getSiteIds(Long userId) {
        LambdaQueryWrapper<UserSite> qw = new LambdaQueryWrapper<>();
        qw.eq(UserSite::getUserId, userId);
        List<UserSite> links = baseMapper.selectList(qw);
        List<Long> ids = new ArrayList<>();
        for (UserSite link : links) {
            ids.add(link.getSiteId());
        }
        return ids;
    }
}
