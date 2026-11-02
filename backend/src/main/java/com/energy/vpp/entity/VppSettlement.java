package com.energy.vpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * VPP 结算实体（vpp_settlement）。
 */
@Data
@TableName("vpp_settlement")
public class VppSettlement {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 签约ID */
    private Long signingId;

    /** 结算周期 yyyy-MM */
    private String period;

    /** 容量补偿 */
    private BigDecimal capacityCompensation;

    /** 电量补偿 */
    private BigDecimal energyCompensation;

    /** 合计 */
    private BigDecimal total;

    /** 本次结算所用容量单价 元/kW·月（结算计算结果回显，不入库——表无此列） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private BigDecimal capacityPriceUsed;

    /** 本次结算所用电量单价 元/kWh（结算计算结果回显，不入库——表无此列） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private BigDecimal energyPriceUsed;

    /** 单价来源：signing=签约行级单价 / fallback=历史签约无单价回退旧固定价（回显用，不入库） */
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private String priceSource;
}
