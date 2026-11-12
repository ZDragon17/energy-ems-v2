package com.energy.alert.dto;

import lombok.Data;

/**
 * 告警通知渠道保存请求（新建/编辑共用；字段校验在服务层，统一返回 400 文案）。
 */
@Data
public class AlertChannelRequest {

    private String name;

    private String url;

    /** 留空：新建=不设密钥；编辑=保持原密钥 */
    private String secret;

    /** info / important / urgent，缺省 important */
    private String minLevel;

    /** 1 启用 / 0 停用，缺省 1 */
    private Integer enabled;
}
