package com.energy.vpp.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 调度录入请求。
 */
@Data
public class DispatchRequest {

    /** 签约ID */
    private Long signingId;

    /** 调度日期 */
    private LocalDate dispatchDate;

    /** 削减功率 kW */
    private BigDecimal reductionKw;

    /** 时长 h */
    private BigDecimal hours;

    /** 备注 */
    private String remark;
}
