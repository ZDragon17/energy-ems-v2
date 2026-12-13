package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbMapTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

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

    /** 声明式表达式（jsonb ↔ Map） */
    @TableField(typeHandler = JsonbMapTypeHandler.class)
    private Map<String, Object> expression;

    private String severity;

    private Boolean enabled;

    private Integer version;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
