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
 * 领域对象关系（domain_relation，V96）。
 */
@Data
@TableName(value = "domain_relation", autoResultMap = true)
public class DomainRelation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String domain;

    private String relationType;

    private Long fromObjectId;

    private Long toObjectId;

    /** 结构化属性（jsonb ↔ Map） */
    @TableField(typeHandler = JsonbMapTypeHandler.class)
    private Map<String, Object> attributes;

    private String status;

    private LocalDate validFrom;

    private LocalDate validTo;

    private LocalDateTime createTime;
}
