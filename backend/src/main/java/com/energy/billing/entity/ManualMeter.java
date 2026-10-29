package com.energy.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 手工抄表实体（manual_meter）。
 */
@Data
@TableName("manual_meter")
public class ManualMeter {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 抄表日期 */
    private LocalDate recordDate;

    /** 表码读数 kWh */
    private BigDecimal kwh;

    /** 备注 */
    private String remark;
}
