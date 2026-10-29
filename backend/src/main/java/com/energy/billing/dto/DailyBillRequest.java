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
}
