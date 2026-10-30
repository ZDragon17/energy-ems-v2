package com.energy.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 日账单实体（bill_daily）。
 */
@Data
@TableName("bill_daily")
public class BillDaily {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 账单日期 */
    private LocalDate billDate;

    /** 总电量 kWh */
    private BigDecimal kwh;

    /** 峰段电量 kWh */
    private BigDecimal peakKwh;

    /** 平段电量 kWh */
    private BigDecimal flatKwh;

    /** 谷段电量 kWh */
    private BigDecimal valleyKwh;

    /** 电度电费（元） */
    private BigDecimal energyFee;

    /** 需量电费（元） */
    private BigDecimal demandFee;

    /** 总电费（元） */
    private BigDecimal totalFee;

    /** 冲正来源单ID（本单为冲正单时指向原单） */
    private Long reversedOf;

    /** 冲正原因 */
    private String reversalReason;
}

