package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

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

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String attributes;

    private String status;

    private Integer version;

    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    private Long createdBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
