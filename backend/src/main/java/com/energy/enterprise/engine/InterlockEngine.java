package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 控制联锁判定引擎。
 *
 * <p>联锁条件以「对象属性 + 期望值」表达（例如并网点开关=closed、储能 SOC 不低于 20）。
 * 判定取全部阻断性条件的与：任一不满足即 block，并返回逐条原因，
 * 供命令下发前的门禁与现场记录使用。</p>
 *
 * <p>属性取自调用方传入的设备/站点上下文快照，引擎本身不查库，
 * 便于在无设备联调环境里复现判定逻辑。</p>
 */
public final class InterlockEngine {

    /** 联锁条件。 */
    public record Condition(
            String code,
            String field,
            String operator,
            String expected,
            boolean blocking) {
    }

    /** 单条判定结果。 */
    public record ConditionResult(String code, String field, boolean satisfied, String reason) {
    }

    /** 汇总判定结果。 */
    public record InterlockResult(boolean allowed, List<ConditionResult> conditions, List<String> blockedBy) {
    }

    private InterlockEngine() {
    }

    /** 判定联锁。 */
    public static InterlockResult evaluate(List<Condition> conditions, Map<String, Object> context) {
        Map<String, Object> values = context == null ? Map.of() : context;
        List<ConditionResult> results = new ArrayList<>();
        List<String> blockedBy = new ArrayList<>();
        List<Condition> effective = conditions == null ? List.of() : conditions;
        for (Condition condition : effective) {
            if (condition == null || condition.field() == null || condition.field().isBlank()) {
                throw new BusinessException("联锁条件缺少字段名");
            }
            Object actual = values.get(condition.field());
            boolean missing = actual == null || actual instanceof String text && text.isBlank();
            boolean satisfied = compare(actual, condition.operator(), condition.expected(), missing);
            String reason = missing ? condition.field() + " 缺少配置值"
                    : condition.field() + "=" + actual + " " + condition.operator() + " "
                            + condition.expected() + (satisfied ? " 满足" : " 不满足");
            results.add(new ConditionResult(condition.code(), condition.field(), satisfied, reason));
            if (!satisfied && condition.blocking()) {
                blockedBy.add(condition.code() == null ? condition.field() : condition.code());
            }
        }
        return new InterlockResult(blockedBy.isEmpty(), results, blockedBy);
    }

    private static boolean compare(Object actual, String operator, String expected, boolean missing) {
        String op = operator == null ? "equals" : operator.toLowerCase(Locale.ROOT);
        String actualText = String.valueOf(actual);
        return switch (op) {
            case "equals" -> !missing && actualText.equals(expected);
            case "not_equals" -> !missing && !actualText.equals(expected);
            case "gt", ">" -> !missing && compareNumeric(actual, expected) > 0;
            case "gte", ">=" -> !missing && compareNumeric(actual, expected) >= 0;
            case "lt", "<" -> !missing && compareNumeric(actual, expected) < 0;
            case "lte", "<=" -> !missing && compareNumeric(actual, expected) <= 0;
            case "in" -> !missing && expected != null && expected.contains(actualText);
            default -> throw new BusinessException("未知联锁比较符: " + operator);
        };
    }

    private static int compareNumeric(Object actual, String expected) {
        try {
            return new java.math.BigDecimal(String.valueOf(actual))
                    .compareTo(new java.math.BigDecimal(expected));
        } catch (NumberFormatException e) {
            throw new BusinessException("联锁数值比较非法值: " + actual);
        }
    }
}
