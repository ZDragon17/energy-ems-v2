package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 数据质量发现项（data_quality_finding，V97）。 */
@Data
@TableName(value = "data_quality_finding", autoResultMap = true)
public class DataQualityFinding {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private Long deviceId;

    private String metric;

    private String kind;

    private LocalDateTime windowStart;

    private LocalDateTime windowEnd;

    private BigDecimal observedValue;

    private BigDecimal expectedValue;

    private BigDecimal deviationScore;

    private String severity;

    private String status;

    private String resolution;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String detail;

    private String algorithmVersion;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
