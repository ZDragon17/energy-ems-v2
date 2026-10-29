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
}
