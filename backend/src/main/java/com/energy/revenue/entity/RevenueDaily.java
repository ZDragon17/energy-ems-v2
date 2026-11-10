package com.energy.revenue.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 日收益实体（revenue_daily）。
 */
@Data
@TableName("revenue_daily")
public class RevenueDaily {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 收益日期 */
    private LocalDate revenueDate;

    /** 峰谷套利收益 */
    private BigDecimal arbitrageFee;

    /** 需量管理节省 */
    private BigDecimal demandSaveFee;

    /** 充电电费（代收） */
    private BigDecimal chargeFee;

    /** 服务费收入 */
    private BigDecimal serviceFee;

    /** 合计 */
    private BigDecimal total;

    /** 冲正来源单ID（本单为冲正单时指向原单） */
    private Long reversedOf;

    /** 冲正原因 */
    private String reversalReason;
}

