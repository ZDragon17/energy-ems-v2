package com.energy.billing.dto;

import lombok.Data;

/**
 * 生成月账单请求。
 */
@Data
public class MonthlyBillRequest {

    /** 站点ID */
    private Long siteId;

    /** 账单月份 yyyy-MM */
    private String yyyyMM;

    /** 补算轮次：缺省 1；费率变更重算时显式递增 */
    private Integer billVersion;
}
