package com.energy.vpp.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 签约请求。
 */
@Data
public class SigningRequest {

    /** 站点ID */
    private Long siteId;

    /** 可调容量 kW */
    private BigDecimal adjustableKw;

    /** 开始日期 */
    private LocalDate startDate;

    /** 结束日期 */
    private LocalDate endDate;

    /** 状态 */
    private String status;
}
