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
}
