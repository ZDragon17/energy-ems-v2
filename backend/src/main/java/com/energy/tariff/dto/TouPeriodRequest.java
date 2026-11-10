package com.energy.tariff.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalTime;

/**
 * 新增分时时段请求。
 */
@Data
public class TouPeriodRequest {

    /** 时段类型：peak / flat / valley */
    @NotBlank(message = "periodType 不能为空")
    private String periodType;

    /** 起始时刻 */
    @NotNull(message = "startTime 不能为空")
    private LocalTime startTime;

    /** 结束时刻 */
    @NotNull(message = "endTime 不能为空")
    private LocalTime endTime;

    /** 单价 */
    @NotNull(message = "price 不能为空")
    private BigDecimal price;
}
