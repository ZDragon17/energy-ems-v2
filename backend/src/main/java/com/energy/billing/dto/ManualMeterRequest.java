package com.energy.billing.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 手工抄表录入请求。
 */
@Data
public class ManualMeterRequest {

    /** 站点ID */
    private Long siteId;

    /** 抄表日期 */
    private LocalDate recordDate;

    /** 表码读数 kWh */
    private BigDecimal kwh;

    /** 备注 */
    private String remark;
}
