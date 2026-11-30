package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbMapTypeHandler;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 企业能源领域对象（domain_object，V96）。
 */
@Data
@TableName(value = "domain_object", autoResultMap = true)
public class DomainObject {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String domain;

    private String objectType;

    private String code;

    private String name;

    /** 结构化属性（jsonb ↔ Map，接口两侧对称） */
    @TableField(typeHandler = JsonbMapTypeHandler.class)
    private Map<String, Object> attributes;

    private String status;

    private Integer version;

    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    private Long createdBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
