package com.energy.site.service.impl;

import com.energy.common.spi.VisibleSitesProvider;
import com.energy.site.service.ISiteService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 可见站点 SPI 实现：委托同模块的 {@link ISiteService}（绑定关系与超管判定逻辑的唯一归属）。
 */
@Service
@RequiredArgsConstructor
public class VisibleSitesProviderImpl implements VisibleSitesProvider {

    private final ISiteService siteService;

    @Override
    public List<Long> visibleSiteIds(Long userId) {
        return siteService.getVisibleSiteIds(userId);
    }
}
