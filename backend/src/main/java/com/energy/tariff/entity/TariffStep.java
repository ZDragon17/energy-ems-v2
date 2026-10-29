package com.energy.tariff.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 阶梯电价档实体，对应表 tariff_step。
 */
@Data
@TableName("tariff_step")
public class TariffStep {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属方案ID */
    private Long schemeId;

    /** 档位序号 */
    private Integer stepIndex;

    /** 下限电量（含） */
    private BigDecimal lowerKwh;

    /** 上限电量（不含，可空） */
    private BigDecimal upperKwh;

    /** 单价 */
    private BigDecimal price;
}
