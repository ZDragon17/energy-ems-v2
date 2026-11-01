package com.energy.vpp.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 调度录入请求。
 *
 * <p>必填字段走 @NotNull（Controller @Valid 触发 400），服务层保留二次判空
 * 兜底（供非 HTTP 编程式调用）。</p>
 */
@Data
public class DispatchRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 签约ID */
    @NotNull(message = "signingId 不能为空")
    private Long signingId;

    /** 调度日期 */
    @NotNull(message = "dispatchDate 不能为空")
    private LocalDate dispatchDate;

    /** 削减功率 kW */
    @NotNull(message = "reductionKw 不能为空")
    private BigDecimal reductionKw;

    /** 时长 h */
    @NotNull(message = "hours 不能为空")
    private BigDecimal hours;

    /** 备注 */
    private String remark;
}
