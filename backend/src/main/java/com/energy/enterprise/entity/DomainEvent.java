package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 领域事件审计留痕（domain_event，V96）。
 */
@Data
@TableName(value = "domain_event", autoResultMap = true)
public class DomainEvent {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String domain;

    private String eventType;

    private Long objectId;

    private String eventKey;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String payload;

    private String outcome;

    private LocalDateTime createTime;
}
