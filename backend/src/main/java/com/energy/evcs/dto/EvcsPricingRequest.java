package com.energy.evcs.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 充电定价设置请求。
 *
 * <p>单价上限 100 元/kWh、小数最多 4 位，与库列 NUMERIC(10,4) 对齐并挡住明显录错的数量级。</p>
 */
@Data
public class EvcsPricingRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 站点ID */
    @NotNull(message = "站点ID不能为空")
    private Long siteId;

    /** 电费单价（元/kWh） */
    @NotNull(message = "电费单价不能为空")
    @DecimalMin(value = "0", message = "电费单价不能小于 0")
    @DecimalMax(value = "100", message = "电费单价不能大于 100")
    @Digits(integer = 3, fraction = 4, message = "电费单价整数最多 3 位、小数最多 4 位")
    private BigDecimal energyPrice;

    /** 服务费单价（元/kWh） */
    @NotNull(message = "服务费单价不能为空")
    @DecimalMin(value = "0", message = "服务费单价不能小于 0")
    @DecimalMax(value = "100", message = "服务费单价不能大于 100")
    @Digits(integer = 3, fraction = 4, message = "服务费单价整数最多 3 位、小数最多 4 位")
    private BigDecimal servicePrice;
}
