package com.energy.evcs.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 站点当前生效的充电定价。
 */
@Data
public class EvcsPricingVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 站点ID */
    private Long siteId;

    /** 电费单价（元/kWh） */
    private BigDecimal energyPrice;

    /** 服务费单价（元/kWh） */
    private BigDecimal servicePrice;

    /** 生效日期 */
    private LocalDate effectiveDate;
}
