package com.energy.billing.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * 生成日账单请求。
 */
@Data
public class DailyBillRequest {

    /** 站点ID */
    private Long siteId;

    /** 账单日期 */
    private LocalDate date;

    /** 补算轮次：缺省 1；费率变更重算时显式递增 */
    private Integer billVersion;
}
