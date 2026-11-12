package com.energy.alert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 告警站外通知渠道（alert_channel）：租户级 webhook。
 */
@Data
@TableName("alert_channel")
public class AlertChannel {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 渠道名（如 运维值班群） */
    private String name;

    /** 回调地址（公网 http/https，经 OutboundUrlGuard 校验） */
    private String url;

    /** 随 X-Webhook-Secret 请求头发送；接口不回显 */
    private String secret;

    /** 最低推送级别：info / important / urgent */
    private String minLevel;

    /** 1=启用 0=停用 */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
