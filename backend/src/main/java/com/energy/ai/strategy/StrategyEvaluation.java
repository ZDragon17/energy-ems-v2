package com.energy.ai.strategy;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 策略离线评估记录（strategy_evaluation 表）。
 */
@Data
@TableName("strategy_evaluation")
public class StrategyEvaluation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long strategyId;

    private LocalDate evalWindowStart;

    private LocalDate evalWindowEnd;

    /** 基线（现行策略）窗口套利 */
    private BigDecimal baselineArbitrage;

    /** 评估策略窗口套利 */
    private BigDecimal strategyArbitrage;

    /** 提升百分比 */
    private BigDecimal improvementPct;

    private Integer sampleDays;

    private String detailJson;

    private LocalDateTime createTime;
}
