package com.energy.alert.dto;

import com.energy.alert.entity.AlertChannel;

/**
 * 告警通知渠道对外视图：密钥不回显，只告知是否已设置。
 */
public record AlertChannelVO(Long id, String name, String url, boolean secretSet,
                             String minLevel, Integer enabled) {

    public static AlertChannelVO of(AlertChannel c) {
        return new AlertChannelVO(c.getId(), c.getName(), c.getUrl(),
                c.getSecret() != null && !c.getSecret().isBlank(), c.getMinLevel(), c.getEnabled());
    }
}
