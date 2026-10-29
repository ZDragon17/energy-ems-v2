package com.energy.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 账单明细项实体（bill_item）。
 */
@Data
@TableName("bill_item")
public class BillItem {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 关联账单ID */
    private Long billId;

    /** 账单类型：daily / monthly */
    private String billType;

    /** 明细类型 */
    private String itemType;

    /** 明细名称 */
    private String itemName;

    /** 金额 */
    private BigDecimal amount;

    /** 扩展明细 JSON */
    private String detailJson;
}
