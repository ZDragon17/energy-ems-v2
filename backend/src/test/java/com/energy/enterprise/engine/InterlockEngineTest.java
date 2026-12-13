package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 联锁判定引擎单测。 */
class InterlockEngineTest {

    @Test
    void missingOrBlankConfigCannotSatisfyNotEquals() {
        var rules = List.of(condition("guard", "gridSwitch", "not_equals", "open", true));
        org.junit.jupiter.api.Assertions.assertFalse(InterlockEngine.evaluate(rules, Map.of()).allowed());
        org.junit.jupiter.api.Assertions.assertFalse(InterlockEngine.evaluate(rules, Map.of("gridSwitch", " ")).allowed());
    }

    private static InterlockEngine.Condition condition(String code, String field,
            String operator, String expected, boolean blocking) {
        return new InterlockEngine.Condition(code, field, operator, expected, blocking);
    }

    @Test
    @DisplayName("全部阻断条件满足才放行")
    void allConditionsSatisfied() {
        List<InterlockEngine.Condition> conditions = List.of(
                condition("grid", "gridSwitch", "equals", "closed", true),
                condition("soc", "soc", "gte", "20", true));
        InterlockEngine.InterlockResult result = InterlockEngine.evaluate(
                conditions, Map.of("gridSwitch", "closed", "soc", 45));
        assertTrue(result.allowed());
        assertEquals(0, result.blockedBy().size());
    }

    @Test
    @DisplayName("任一阻断条件不满足即拦截并给出原因")
    void blockedByUnsatisfiedCondition() {
        List<InterlockEngine.Condition> conditions = List.of(
                condition("grid", "gridSwitch", "equals", "closed", true),
                condition("soc", "soc", "gte", "20", true));
        InterlockEngine.InterlockResult result = InterlockEngine.evaluate(
                conditions, Map.of("gridSwitch", "open", "soc", 45));
        assertFalse(result.allowed());
        assertEquals(List.of("grid"), result.blockedBy());
    }

    @Test
    @DisplayName("非阻断条件不满足不拦截")
    void nonBlockingConditionIgnored() {
        List<InterlockEngine.Condition> conditions = List.of(
                condition("warn", "temperature", "lt", "80", false));
        InterlockEngine.InterlockResult result = InterlockEngine.evaluate(
                conditions, Map.of("temperature", 95));
        assertTrue(result.allowed());
        assertFalse(result.conditions().get(0).satisfied());
    }

    @Test
    @DisplayName("未知比较符与缺字段条件拒绝")
    void invalidConditionRejected() {
        assertThrows(BusinessException.class, () -> InterlockEngine.evaluate(
                List.of(condition("bad", "x", "matches", "y", true)), Map.of()));
        assertThrows(BusinessException.class, () -> InterlockEngine.evaluate(
                List.of(condition("bad", null, "equals", "y", true)), Map.of()));
    }
}
