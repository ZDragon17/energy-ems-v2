package com.energy.vpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 签约实体（vpp_signing）。
 */
@Data
@TableName("vpp_signing")
public class VppSigning {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 可调容量 kW */
    private BigDecimal adjustableKw;

    /** 容量补偿单价 元/kW·月（V14；空=历史签约无单价，结算回退旧固定价 15） */
    private BigDecimal capacityPricePerKw;

    /** 电量补偿单价 元/kWh（V14；空=历史签约无单价，结算回退旧固定价 0.5） */
    private BigDecimal energyPricePerKwh;

    /** 签约开始日期 */
    private LocalDate startDate;

    /** 签约结束日期 */
    private LocalDate endDate;

    /** 状态：signed / terminated */
    private String status;

    /** 解约生效日：自该日 00:00 起无效（最后有效日=该日前一天）；NULL=未登记或历史终止日待核实 */
    private LocalDate terminationEffectiveDate;
}
