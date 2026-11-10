package com.energy.tariff.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 分时时段实体，对应表 tariff_tou_period。
 */
@Data
@TableName("tariff_tou_period")
public class TariffTouPeriod {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属方案ID */
    private Long schemeId;

    /** 时段类型：peak / flat / valley */
    private String periodType;

    /** 起始时刻 */
    private LocalTime startTime;

    /** 结束时刻 */
    private LocalTime endTime;

    /** 单价（元/kWh） */
    private BigDecimal price;
}
