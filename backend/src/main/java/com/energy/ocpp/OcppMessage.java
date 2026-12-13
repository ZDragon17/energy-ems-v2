package com.energy.ocpp;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;

/**
 * OCPP 2.0.1 JSON/WAMP 消息帧（Part 4 OCPP-J）。
 *
 * <pre>
 * CALL       [2, "messageId", "Action", {payload}]
 * CALLRESULT [3, "messageId", {payload}]
 * CALLERROR  [4, "messageId", "errorCode", "errorDescription", {errorDetails}]
 * </pre>
 *
 * <p>解析严格 fail-closed：数组长度、帧类型、messageId 长度都按规范校验，
 * 不合法直接抛异常由 handler 回 CALLERROR(FormatError)，绝不猜测动作。</p>
 */
public record OcppMessage(int type, String messageId, String action,
                          JsonNode payload, String errorCode, String errorDescription) {

    public static final int CALL = 2;
    public static final int CALLRESULT = 3;
    public static final int CALLERROR = 4;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_MESSAGE_ID = 36;

    public static OcppMessage parse(String text) {
        JsonNode root;
        try {
            root = MAPPER.readTree(text == null ? "" : text);
        } catch (Exception e) {
            throw new BusinessException(400, "OCPP 帧不是合法 JSON");
        }
        if (root == null || !root.isArray() || root.size() < 3) {
            throw new BusinessException(400, "OCPP 帧须为至少 3 元素的数组");
        }
        int type = root.get(0).asInt();
        String id = text(root.get(1));
        if (id == null || id.isBlank() || id.length() > MAX_MESSAGE_ID) {
            throw new BusinessException(400, "OCPP messageId 缺失或超过 " + MAX_MESSAGE_ID + " 字符");
        }
        return switch (type) {
            case CALL -> {
                if (root.size() != 4 || text(root.get(2)) == null || root.get(3) == null
                        || !root.get(3).isObject()) {
                    throw new BusinessException(400, "CALL 帧格式错误: [2,id,action,payload]");
                }
                yield new OcppMessage(CALL, id, text(root.get(2)), root.get(3), null, null);
            }
            case CALLRESULT -> {
                if (root.size() != 3 || root.get(2) == null) {
                    throw new BusinessException(400, "CALLRESULT 帧格式错误: [3,id,payload]");
                }
                yield new OcppMessage(CALLRESULT, id, null, root.get(2), null, null);
            }
            case CALLERROR -> {
                if (root.size() != 5 || text(root.get(2)) == null || text(root.get(3)) == null) {
                    throw new BusinessException(400, "CALLERROR 帧格式错误: [4,id,code,desc,details]");
                }
                yield new OcppMessage(CALLERROR, id, null, root.get(4),
                        text(root.get(2)), text(root.get(3)));
            }
            default -> throw new BusinessException(400, "未知 OCPP 消息类型: " + type);
        };
    }

    /**
     * 构造 CSMS → 桩的 CALL 帧（远程命令唯一入口，禁止散落手写 JSON 数组）。
     *
     * @param messageId UUID（≤36 字符）
     * @param action    OCPP Action
     * @param payload   Request payload
     * @return CALL 帧对象
     */
    public static OcppMessage call(String messageId, String action, JsonNode payload) {
        if (messageId == null || messageId.isBlank() || messageId.length() > MAX_MESSAGE_ID) {
            throw new BusinessException(400, "OCPP CALL messageId 缺失或超过 " + MAX_MESSAGE_ID + " 字符");
        }
        if (action == null || action.isBlank()) {
            throw new BusinessException(400, "OCPP CALL action 缺失");
        }
        return new OcppMessage(CALL, messageId, action,
                payload == null ? MAPPER.createObjectNode() : payload, null, null);
    }

    public static OcppMessage callResult(String messageId, JsonNode payload) {
        return new OcppMessage(CALLRESULT, messageId, null,
                payload == null ? MAPPER.createObjectNode() : payload, null, null);
    }

    public static OcppMessage callError(String messageId, String code, String description) {
        return new OcppMessage(CALLERROR, messageId, null, MAPPER.createObjectNode(),
                code, description);
    }

    /** 序列化为 WebSocket 文本帧 */
    public String serialize() {
        ArrayNode arr = MAPPER.createArrayNode();
        arr.add(type);
        arr.add(messageId);
        if (type == CALL) {
            arr.add(action);
            arr.add(payload);
        } else if (type == CALLRESULT) {
            arr.add(payload);
        } else {
            arr.add(errorCode);
            arr.add(errorDescription);
            arr.add(payload);
        }
        return arr.toString();
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }
}
