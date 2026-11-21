package com.energy.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 月账单实体（bill_monthly）。
 */
@Data
@TableName("bill_monthly")
public class BillMonthly {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 账单月份 yyyy-MM */
    private String billMonth;

    /** 总电量 kWh */
    private BigDecimal kwh;

    /** 电度电费 */
    private BigDecimal energyFee;

    /** 需量电费 */
    private BigDecimal demandFee;

    /** 总电费 */
    private BigDecimal totalFee;

    /** 状态：generated（生成）→ confirmed（客户确认，V79）→ paid（结清，V79） */
    private String status;

    /** 参与汇总的日账单计量范围。存在未记录范围的存量日单时为空。 */
    private String meterScope;

    /** 已封账时指向锁定的自然月账期。 */
    private Long billingPeriodId;
}
