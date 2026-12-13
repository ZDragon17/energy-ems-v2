package com.energy.billing.dto;

import lombok.Data;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;


/**
 * 生成月账单请求。
 */
@Data
public class MonthlyBillRequest {

    /** 站点ID */
    @NotNull(message = "siteId 不能为空")
    private Long siteId;

    /** 账单月份 yyyy-MM */
    @NotBlank(message = "yyyyMM 不能为空（注意字段名是 yyyyMM，不是 month）")
    @Pattern(regexp = "\\d{4}-\\d{2}", message = "yyyyMM 格式须为 yyyy-MM，如 2026-10")
    private String yyyyMM;

    /** 补算轮次：缺省 1；费率变更重算时显式递增 */
    private Integer billVersion;
}
