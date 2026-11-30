package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 市场清算结果（market_clearing_result，V97）。 */
@Data
@TableName(value = "market_clearing_result", autoResultMap = true)
public class MarketClearingResult {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String period;

    private String market;

    private String product;

    private String baselineMethod;

    private BigDecimal baselineKwh;

    private BigDecimal scheduledKwh;

    private BigDecimal measuredKwh;

    private BigDecimal deviationKwh;

    private BigDecimal deviationRate;

    private BigDecimal deadbandKwh;

    private BigDecimal assessmentKwh;

    private BigDecimal penaltyAmount;

    private BigDecimal penaltyCoefficient;

    private BigDecimal capacityObligationKw;

    private BigDecimal capacityPricePerKw;

    private BigDecimal capacityPayment;

    private String currency;

    private String algorithmVersion;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private String inputSnapshot;

    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
