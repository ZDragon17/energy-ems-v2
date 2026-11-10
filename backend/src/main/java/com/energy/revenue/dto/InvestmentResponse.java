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

    /** 初始投资（元）——取 site.initial_investment；null=站点未配置 */
    private BigDecimal initialInvestment;

    /** 提示语（如「站点未配置初始投资额」）；正常时为 null */
    private String message;

    /** 简单回收周期（月）；null 表示无法回收 */
    private Integer paybackMonths;
}
