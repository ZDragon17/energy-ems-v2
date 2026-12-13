package com.energy.vpp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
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

    /** 时长 h（单次调度 ≤ 24h，与响应时长口径一致） */
    @NotNull(message = "hours 不能为空")
    @DecimalMin(value = "0.01", message = "hours 必须 > 0")
    @DecimalMax(value = "24", message = "hours 不能超过 24 小时")
    private BigDecimal hours;

    /** 备注 */
    private String remark;
}
