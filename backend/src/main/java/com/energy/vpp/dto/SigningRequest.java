package com.energy.vpp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 签约请求。
 */
@Data
public class SigningRequest {

    /** 站点ID */
    @NotNull(message = "siteId 不能为空")
    private Long siteId;

    /** 可调容量 kW */
    @NotNull(message = "adjustableKw 不能为空")
    @DecimalMin(value = "0.01", message = "adjustableKw 必须 > 0")
    private BigDecimal adjustableKw;

    /** 容量补偿单价 元/kW·月（可选；不传=沿用旧固定价口径）。复审 SEC-05：加金额上界防天文数字结算 */
    @DecimalMin(value = "0.01", message = "capacityPricePerKw 必须 > 0")
    @DecimalMax(value = "10000", message = "capacityPricePerKw 上限 10000 元/kW·月")
    private BigDecimal capacityPricePerKw;

    /** 电量补偿单价 元/kWh（可选；不传=沿用旧固定价口径）。复审 SEC-05：加金额上界 */
    @DecimalMin(value = "0.01", message = "energyPricePerKwh 必须 > 0")
    @DecimalMax(value = "100", message = "energyPricePerKwh 上限 100 元/kWh")
    private BigDecimal energyPricePerKwh;

    /** 开始日期（必填：无签约期则结算期间校验永远拒绝，产生「-- ~ --」死签约） */
    @NotNull(message = "startDate 不能为空")
    private LocalDate startDate;

    /** 结束日期（必填） */
    @NotNull(message = "endDate 不能为空")
    private LocalDate endDate;

    /** 状态 */
    private String status;
}
