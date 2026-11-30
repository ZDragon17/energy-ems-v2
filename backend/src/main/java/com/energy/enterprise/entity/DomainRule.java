package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 声明式领域规则（domain_rule，V96）。
 */
@Data
@TableName(value = "domain_rule", autoResultMap = true)
public class DomainRule {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String domain;

    private String ruleType;

    private String code;

    private String name;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String expression;

    private String severity;

    private Boolean enabled;

    private Integer version;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
