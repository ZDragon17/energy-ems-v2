package com.energy.ocpp;

import com.energy.ocpp.mapper.OcppMessageReceiptMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 入站 CALL 幂等仓储：占位（reserve）→ 执行副作用 → 回填响应 payload（complete）。
 *
 * <p>冲突方不得执行第二次副作用，只能轮询缓存；轮询逻辑在
 * {@code OcppWebSocketEndpoint#waitForCached} 中实现（3 × 100ms）。</p>
 */
@Service
@RequiredArgsConstructor
public class OcppReceiptService {

    private final OcppMessageReceiptMapper mapper;
    private final ObjectMapper objectMapper;

    /**
     * 查已完成回执的响应 payload。
     *
     * @param tenantId 租户ID
     * @param cpId     桩编号
     * @param msgId    messageId
     * @return 响应 payload；不存在或未完成返回 null
     */
    public JsonNode findCached(Long tenantId, String cpId, String msgId) {
        String json = mapper.findResponseJson(tenantId, cpId, msgId);
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            // 脏数据按未命中处理：宁可报 duplicate in progress，也不重放未知内容
            return null;
        }
    }

    /**
     * 幂等占位。
     *
     * @param tenantId 租户ID
     * @param cpId     桩编号
     * @param msgId    messageId
     * @param action   OCPP action
     * @return true=获得处理权；false=已有并发/重放
     */
    public boolean reserve(Long tenantId, String cpId, String msgId, String action) {
        return mapper.reserve(tenantId, cpId, msgId, action) > 0;
    }

    /**
     * 以会话上下文占位（端点主用法）。
     *
     * @param ctx   会话上下文
     * @param msgId messageId
     * @param action OCPP action
     * @return true=获得处理权
     */
    public boolean reserve(OcppContext ctx, String msgId, String action) {
        return reserve(ctx.tenantId(), ctx.chargePointId(), msgId, action);
    }

    /**
     * 回填响应 payload（不是整帧）。
     *
     * @param tenantId 租户ID
     * @param cpId     桩编号
     * @param msgId    messageId
     * @param responsePayload 响应 payload
     */
    public void complete(Long tenantId, String cpId, String msgId, JsonNode responsePayload) {
        JsonNode payload = responsePayload == null ? objectMapper.createObjectNode() : responsePayload;
        try {
            mapper.complete(tenantId, cpId, msgId, objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("缓存 OCPP 回执失败", e);
        }
    }

    /**
     * 以会话上下文回填（端点主用法）。
     *
     * @param ctx   会话上下文
     * @param msgId messageId
     * @param responsePayload 响应 payload
     */
    public void complete(OcppContext ctx, String msgId, JsonNode responsePayload) {
        complete(ctx.tenantId(), ctx.chargePointId(), msgId, responsePayload);
    }

    /**
     * 释放未完成的幂等占位（复审 M-01）：dispatch 异常 / complete 失败时必须删除 PENDING 行，
     * 否则同 messageId 重放会长期命中「占位存在但 response_json 永为 NULL」而卡到 7 天 purge。
     * 只删 {@code response_json IS NULL} 的行，绝不删除已完成回执（保护幂等重放）。
     *
     * @param tenantId 租户ID
     * @param cpId     桩编号
     * @param msgId    messageId
     */
    public void deleteReservation(Long tenantId, String cpId, String msgId) {
        mapper.deleteReservation(tenantId, cpId, msgId);
    }

    /** 以会话上下文释放未完成占位（端点主用法）。 */
    public void deleteReservation(OcppContext ctx, String msgId) {
        deleteReservation(ctx.tenantId(), ctx.chargePointId(), msgId);
    }

    /**
     * 清理过期回执。
     *
     * @param days 保留天数，≤0 时不执行
     */
    public void purgeExpired(int days) {
        if (days > 0) {
            mapper.purgeExpired(days);
        }
    }
}
