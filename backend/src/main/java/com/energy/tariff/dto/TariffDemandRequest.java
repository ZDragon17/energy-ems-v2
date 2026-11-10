package com.energy.tariff.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 需量电价请求（tariff_demand）。
 */
@Data
public class TariffDemandRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 需量单价（元/kW） */
    @NotNull(message = "pricePerKw 不能为空")
    private BigDecimal pricePerKw;

    /** 需量类型：max / forecast */
    @NotBlank(message = "demandType 不能为空")
    private String demandType;
}
