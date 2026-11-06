package com.energy.carbon;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 排放因子（emission_factor 表）：碳折算系数，按区域/年度/介质维护。
 */
@Data
@TableName("emission_factor")
public class EmissionFactor implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 区域（v1 固定"全国"；site 有区域字段后可扩展省级因子） */
    private String region;

    /** 因子公告年份 */
    private Integer year;

    /** 介质：electricity（v1 仅电力） */
    private String media;

    /** kgCO₂/kWh */
    private java.math.BigDecimal factor;

    /** 数据来源（公告名/文号） */
    private String source;

    private Integer enabled;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
