package com.energy.tariff.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 阶梯电价档请求（tariff_step）。
 */
@Data
public class TariffStepRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 档位序号 */
    @NotNull(message = "stepIndex 不能为空")
    private Integer stepIndex;

    /** 下限电量（含） */
    @NotNull(message = "lowerKwh 不能为空")
    private BigDecimal lowerKwh;

    /** 上限电量（不含），空 = 上不封顶 */
    private BigDecimal upperKwh;

    /** 单价 */
    @NotNull(message = "price 不能为空")
    private BigDecimal price;
}
