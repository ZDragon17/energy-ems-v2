package com.energy.alert.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/**
 * 告警通知渠道保存请求（新建/编辑共用；字段校验在服务层，统一返回 400 文案）。
 */
@Data
public class AlertChannelRequest {

    private String name;

    /** 渠道类型：webhook / wechat_work / dingtalk / feishu / email，缺省 webhook */
    private String type;

    /** 类型扩展配置 JSON（email: {"recipients":[...]}），缺省 {} */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String config;

    /** 机器人地址可能含凭据，接受输入后避免将其序列化到审计参数。 */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String url;

    /** 留空：新建=不设密钥；编辑=保持原密钥 */
    private String secret;

    /** info / important / urgent，缺省 important */
    private String minLevel;

    /** 1 启用 / 0 停用，缺省 1 */
    private Integer enabled;
}
