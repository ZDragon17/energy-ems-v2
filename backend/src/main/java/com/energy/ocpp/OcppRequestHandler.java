package com.energy.ocpp;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * OCPP 入站 CALL 处理器：每个实现只处理一个 action，由 {@link OcppDispatcher} 路由。
 */
public interface OcppRequestHandler {

    /**
     * 本处理器负责的 OCPP action（必须唯一，重复会导致启动失败）。
     *
     * @return action 名
     */
    String action();

    /**
     * 处理已通过 schema 校验的 Request payload。
     *
     * @param ctx     握手恢复的会话上下文
     * @param payload CALL 帧第 4 元素
     * @return 合法 Response payload（按官方 Response schema 构造）
     */
    JsonNode handle(OcppContext ctx, JsonNode payload);

    /** 当前 UTC 时间（ISO 8601，Z 结尾）。 */
    static String utcNow() {
        return Instant.now().toString();
    }

    /** 安全读取字符串字段。 */
    static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    /** 安全读取整数字段。 */
    static int intValue(JsonNode node, String field, int defaultValue) {
        if (node == null || !node.isObject()) {
            return defaultValue;
        }
        JsonNode value = node.get(field);
        return value == null || !value.isNumber() ? defaultValue : value.asInt();
    }

    /** 安全读取大数字段。 */
    static BigDecimal decimalValue(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || !value.isNumber()) {
            return null;
        }
        return value.isBigDecimal() || value.isDouble() || value.isFloat()
                ? value.decimalValue() : BigDecimal.valueOf(value.asLong());
    }

    /**
     * ISO 8601 时间 → UTC 口径 LocalDateTime；非法/缺失回落到当前 UTC。
     *
     * @param node  payload 节点
     * @param field 时间字段名
     * @return UTC LocalDateTime
     */
    static LocalDateTime time(JsonNode node, String field) {
        String raw = text(node, field);
        if (raw == null || raw.isBlank()) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
        try {
            return OffsetDateTime.parse(raw, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    .atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException e) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
    }
}
