package com.energy.vpp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 结算补录的调度输入（G2-C 契约）。
 *
 * <p>不加签名字段：必须与目标结算同签约、同已结算月份；容量/时长限制在服务层按
 * 原单快照与调度录入同口径校验。</p>
 */
@Data
public class CorrectionDispatchInput implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 调度日期 */
    @NotNull(message = "dispatchDate 不能为空")
    private LocalDate dispatchDate;

    /** 削减功率 kW */
    @NotNull(message = "reductionKw 不能为空")
    @DecimalMin(value = "0.01", message = "reductionKw 必须 > 0")
    private BigDecimal reductionKw;

    /** 时长 h（单次执行 ≤ 24h） */
    @NotNull(message = "hours 不能为空")
    @DecimalMin(value = "0.01", message = "hours 必须 > 0")
    @DecimalMax(value = "24", message = "hours 不能超过 24 小时")
    private BigDecimal hours;
}
