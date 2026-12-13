package com.energy.billing.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

/**
 * 生成日账单请求。
 */
@Data
public class DailyBillRequest {

    /** 站点ID */
    @NotNull(message = "siteId 不能为空")
    private Long siteId;

    /** 账单日期 */
    @NotNull(message = "date 不能为空")
    private LocalDate date;

    /** 补算轮次：缺省 1；费率变更重算时显式递增 */
    private Integer billVersion;
}
