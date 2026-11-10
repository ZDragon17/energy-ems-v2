package com.energy.ai.strategy;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 策略模式字典实体（strategy_mode 表，V14 种子四模式）。
 *
 * <p>下发校验与执行引擎共用：code 唯一，params_schema 描述该模式
 * 可调参数及默认值（JSON），dispatch_strategy.params_json 可覆盖默认值。</p>
 */
@Data
@TableName("strategy_mode")
public class StrategyMode {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 模式编码（唯一），如 STANDARD_ARBITRAGE */
    private String code;

    /** 模式名（中文展示用） */
    private String name;

    private String description;

    /** 参数默认值/表单约束（JSON） */
    private String paramsSchema;

    /** 1 启用 / 0 停用 */
    private Integer enabled;

    private Integer sortNo;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
