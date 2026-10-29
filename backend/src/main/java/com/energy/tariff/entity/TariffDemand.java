package com.energy.tariff.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 需量电价实体，对应表 tariff_demand。
 */
@Data
@TableName("tariff_demand")
public class TariffDemand {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属方案ID */
    private Long schemeId;

    /** 需量单价（元/kW） */
    private BigDecimal pricePerKw;

    /** 需量类型：max / forecast */
    private String demandType;
}
