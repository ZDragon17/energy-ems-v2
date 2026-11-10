package com.energy.revenue.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * 日收益计算请求。
 */
@Data
public class RevenueCalculateRequest {

    /** 站点ID */
    private Long siteId;

    /** 收益日期 */
    private LocalDate date;
}
