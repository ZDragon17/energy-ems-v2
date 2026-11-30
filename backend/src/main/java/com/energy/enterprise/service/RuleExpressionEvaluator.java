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

    /** 校验表达式结构，未知条件直接拒绝，避免配置错误静默不命中。 */
    @SuppressWarnings("unchecked")
    public static void validate(Map<String, Object> expression) {
        if (expression == null || expression.isEmpty()) {
            throw new com.energy.common.exception.BusinessException("规则表达式不能为空");
        }
        if (expression.containsKey("all") || expression.containsKey("any")) {
            Object children = expression.containsKey("all") ? expression.get("all") : expression.get("any");
            if (!(children instanceof List<?> list) || list.isEmpty()) {
                throw new com.energy.common.exception.BusinessException("all/any 必须是非空数组");
            }
            for (Object child : list) {
                if (!(child instanceof Map<?, ?>)) {
                    throw new com.energy.common.exception.BusinessException("条件必须是对象");
                }
                validate((Map<String, Object>) child);
            }
            return;
        }
        if (expression.containsKey("not")) {
            Object child = expression.get("not");
            if (!(child instanceof Map<?, ?>)) {
                throw new com.energy.common.exception.BusinessException("not 必须是规则对象");
            }
            validate((Map<String, Object>) child);
            return;
        }
        if (!expression.containsKey("field")
                || !(expression.containsKey("equals") || expression.containsKey("exceeds")
                        || expression.containsKey("in"))) {
            throw new com.energy.common.exception.BusinessException("未知规则条件: " + expression.keySet());
        }
        if (expression.containsKey("equals") && expression.containsKey("exceeds")) {
            throw new com.energy.common.exception.BusinessException("equals 与 exceeds 不能同时存在");
        }
        if (expression.containsKey("in") && !(expression.get("in") instanceof List<?>)) {
            throw new com.energy.common.exception.BusinessException("in 必须是数组");
        }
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
