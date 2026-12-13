package com.energy.alert.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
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

    /** 渠道类型：webhook / wechat_work / dingtalk / feishu / email（V78） */
    private String type;

    /** 类型扩展配置 JSON（jsonb 列，V78）：email 存 {"recipients":[...]}；其余类型预留 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String config;

    /** 回调地址（公网 http/https，经 OutboundUrlGuard 校验；email 渠道可存 "-" 占位） */
    private String url;

    /** 渠道凭据，接口不回显。编辑时显式写入 null 以原子清除旧凭据。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String secret;

    /** 最低推送级别：info / important / urgent */
    private String minLevel;

    /** 1=启用 0=停用 */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
