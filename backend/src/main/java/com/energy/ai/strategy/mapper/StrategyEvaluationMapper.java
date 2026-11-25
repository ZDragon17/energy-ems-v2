package com.energy.ai.strategy.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.ai.strategy.StrategyEvaluation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 策略评估 Mapper。自定义 SQL 位于 resources/mapper/ai/strategy/StrategyEvaluationMapper.xml。
 */
@Mapper
public interface StrategyEvaluationMapper extends BaseMapper<StrategyEvaluation> {

    /**
     * 幂等插入（V88 指纹唯一索引）：同 (strategy_id, input_fingerprint) 已存在时
     * DO NOTHING 返回 0——双实例并发评估同一输入时，仅一条落库，另一条视为已评估。
     */
    int insertIdempotent(@Param("e") StrategyEvaluation e);
}
