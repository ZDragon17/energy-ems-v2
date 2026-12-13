package com.energy.enterprise.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 声明式规则求值器单测：组合条件、数值阈值、集合判断与脚本注入拒绝。
 */
class RuleExpressionEvaluatorTest {

    private final Map<String, Object> attributes = Map.of(
            "status", "active",
            "powerKw", 125.5,
            "phase", "A");

    @Test
    @DisplayName("all/equals/exceeds 组合命中")
    void allConditionsMatched() {
        Map<String, Object> expression = Map.of("all", List.of(
                Map.of("field", "status", "equals", "active"),
                Map.of("field", "powerKw", "exceeds", 100)));
        assertTrue(RuleExpressionEvaluator.evaluate(expression, attributes).matched());
    }

    @Test
    @DisplayName("任一条件不满足则 all 不命中")
    void allConditionsRejects() {
        Map<String, Object> expression = Map.of("all", List.of(
                Map.of("field", "status", "equals", "active"),
                Map.of("field", "powerKw", "exceeds", 200)));
        assertFalse(RuleExpressionEvaluator.evaluate(expression, attributes).matched());
    }

    @Test
    @DisplayName("any/in/not 组合命中")
    void anyInNotConditions() {
        Map<String, Object> expression = Map.of("any", List.of(
                Map.of("field", "phase", "in", List.of("B", "C")),
                Map.of("not", Map.of("field", "status", "equals", "retired"))));
        assertTrue(RuleExpressionEvaluator.evaluate(expression, attributes).matched());
    }

    @Test
    @DisplayName("未知条件不命中（不会执行脚本内容）")
    void unknownConditionRejected() {
        assertFalse(RuleExpressionEvaluator.evaluate(
                Map.of("script", "Runtime.getRuntime().halt(1)"), attributes).matched());
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> RuleExpressionEvaluator.validate(Map.of("script", "Runtime.getRuntime().halt(1)")));
    }

    @Test
    @DisplayName("空表达式与非法 all 数组在定义阶段被拒绝")
    void invalidExpressionRejected() {
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> RuleExpressionEvaluator.validate(Map.of()));
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> RuleExpressionEvaluator.validate(Map.of("all", "not-an-array")));
    }
}
