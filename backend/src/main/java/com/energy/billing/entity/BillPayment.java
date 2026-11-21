package com.energy.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 月账单收款流水（bill_payment，V79）。
 *
 * <p>账单状态机 {@code generated → confirmed → paid}：确认（客户核对）后可多次
 * 部分收款；合计 ≥ totalFee 置 paid。发票号随收款行登记（可空）。</p>
 */
@Data
@TableName("bill_payment")
public class BillPayment {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    /** 所属月账单 */
    private Long billMonthlyId;

    /** 本次收款金额（元，>0） */
    private BigDecimal amount;

    /** 收款时间 */
    private java.time.OffsetDateTime paidAt;

    /** bank / alipay / wechat / offline / other */
    private String method;

    /** 外部流水号（可选；非空时同账单内唯一） */
    private String reference;

    /** 发票号（可选） */
    private String invoiceNo;

    private java.time.OffsetDateTime invoiceAt;

    private String note;

    /** 登记人：删除权限判定用（V79 建表即含 create_by 列） */
    private Long createBy;

    /** 客户端幂等键（UUID，可选）：同 key 同 payload 重放返回既有行（V82） */
    private String requestKey;

    /** 撤销时间（非空=已撤销）：不参与合计/列表/唯一约束，行保留供幂等重放与审计（V82） */
    private java.time.OffsetDateTime revokedAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
