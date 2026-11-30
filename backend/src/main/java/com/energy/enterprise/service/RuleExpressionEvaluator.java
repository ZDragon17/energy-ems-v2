package com.energy.enterprise.service;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 声明式规则表达式求值器。
 *
 * <p>支持 all/any/not 组合与三种叶子条件：equals/matchesKey/exceeds。
 * 明确不解析脚本、不反射调用 getter、不访问 Spring Bean，
 * 保证租户写入的规则表达式不具备代码执行能力。</p>
 */
public final class RuleExpressionEvaluator {

    private RuleExpressionEvaluator() {
    }

    /** 求值结果。 */
    public record RuleEvaluation(boolean matched, String reason) {
    }

    @SuppressWarnings("unchecked")
    public static RuleEvaluation evaluate(Map<String, Object> expression, Map<String, Object> attributes) {
        if (expression == null || expression.isEmpty()) {
            return new RuleEvaluation(false, "空规则");
        }
        if (expression.containsKey("all")) {
            return combine((List<Object>) expression.get("all"), attributes, true);
        }
        if (expression.containsKey("any")) {
            return combine((List<Object>) expression.get("any"), attributes, false);
        }
        if (expression.containsKey("not")) {
            RuleEvaluation inner = evaluate((Map<String, Object>) expression.get("not"), attributes);
            return new RuleEvaluation(!inner.matched(), inner.matched() ? "取反命中" : "取反不命中");
        }
        return leaf(expression, attributes);
    }

    @SuppressWarnings("unchecked")
    private static RuleEvaluation combine(List<Object> children, Map<String, Object> attributes, boolean requireAll) {
        if (children == null || children.isEmpty()) {
            return new RuleEvaluation(false, "空条件组");
        }
        StringBuilder reason = new StringBuilder();
        for (Object child : children) {
            RuleEvaluation result = evaluate((Map<String, Object>) child, attributes);
            if (requireAll && !result.matched()) {
                return new RuleEvaluation(false, result.reason());
            }
            if (!requireAll && result.matched()) {
                return new RuleEvaluation(true, result.reason());
            }
            if (reason.length() > 0) {
                reason.append("; ");
            }
            reason.append(result.reason());
        }
        return new RuleEvaluation(requireAll, reason.toString());
    }

    private static RuleEvaluation leaf(Map<String, Object> condition, Map<String, Object> attributes) {
        String field = String.valueOf(condition.get("field"));
        Object expected = condition.get("equals");
        if (expected != null) {
            Object actual = attributes.get(field);
            boolean matched = String.valueOf(actual).equals(String.valueOf(expected));
            return new RuleEvaluation(matched, field + "=" + actual + "（期望 " + expected + "）");
        }
        if (condition.containsKey("exceeds")) {
            Object actual = attributes.get(field);
            try {
                boolean matched = actual != null
                        && new BigDecimal(String.valueOf(actual)).compareTo(
                                new BigDecimal(String.valueOf(condition.get("exceeds")))) > 0;
                return new RuleEvaluation(matched, field + "=" + actual + "（超过 "
                        + condition.get("exceeds") + "）");
            } catch (NumberFormatException e) {
                return new RuleEvaluation(false, field + " 非数值");
            }
        }
        if (condition.containsKey("in")) {
            Object actual = attributes.get(field);
            Object values = condition.get("in");
            boolean matched = values instanceof Collection<?> collection && collection.contains(actual);
            return new RuleEvaluation(matched, field + "=" + actual + "（集合 " + values + "）");
        }
        return new RuleEvaluation(false, "未知条件: " + condition);
    }
}
