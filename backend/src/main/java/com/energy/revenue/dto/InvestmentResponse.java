package com.energy.revenue.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 投资回收分析响应。
 */
@Data
public class InvestmentResponse {

    /** 站点ID */
    private Long siteId;

    /** 月均收益 */
    private BigDecimal monthlyAverage;

    /** 初始投资（元）——示例值，后续接入项目投资台账 */
    private BigDecimal initialInvestment;

    /** 简单回收周期（月）；null 表示无法回收 */
    private Integer paybackMonths;
}
