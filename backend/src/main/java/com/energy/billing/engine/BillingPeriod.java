package com.energy.billing.engine;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 账期实体（billing_period 表）：自然月/计费月/结算月并行，状态机
 * draft → reviewing → confirmed → locked（终态），冲正 reversed。
 */
@Data
@TableName("billing_period")
public class BillingPeriod {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    /** natural_month / billing_month / settlement_month */
    private String periodType;

    private LocalDate periodStart;

    private LocalDate periodEnd;

    /** draft / reviewing / confirmed / locked / reversed */
    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
