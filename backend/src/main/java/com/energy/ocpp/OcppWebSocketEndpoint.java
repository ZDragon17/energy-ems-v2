package com.energy.ocpp;

import com.energy.common.context.TenantContext;
import com.energy.ocpp.config.OcppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * OCPP 入站端点：帧大小检查 → 帧解析 → 租户上下文恢复 → 幂等 → 分发 → 应答。
 *
 * <p>每条消息都从 session attributes 的 {@link OcppContext} 恢复租户上下文，
 * 并在 finally 中 clear——WebSocket 线程会复用，不清会串租户。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppWebSocketEndpoint extends TextWebSocketHandler {

    private static final int CLOSE_MESSAGE_TOO_BIG = 1009;
    private static final int CACHE_POLL_TIMES = 3;
    private static final long CACHE_POLL_INTERVAL_MS = 100L;
    private static final String REASON_FRAME_TOO_LARGE = "frame too large";
    private static final String REASON_INVALID_FRAME = "invalid frame";
    private static final String REASON_RETRYABLE_PENDING = "temporary busy, retry later with same messageId";

    private final OcppProperties properties;
    private final OcppSchemaValidator schemaValidator;
    private final OcppReceiptService receiptService;
    private final OcppDispatcher dispatcher;
    private final OcppSessionRegistry registry;
    private final ObjectMapper objectMapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        OcppContext base = contextOf(session);
        if (base == null) {
            log.warn("event=ocpp.connection.no_context cp={}", OcppLogSanitizer.cpId(session.getId()));
            closeQuietly(session, CloseStatus.SERVER_ERROR);
            return;
        }
        OcppContext context = base.withSocket(session);
        session.getAttributes().put(OcppContext.SESSION_ATTRIBUTE, context);
        restoreContext(context);
        try {
            registry.register(new OcppSessionRegistry.Session(context.chargePointId(),
                    context.deviceId(), context.tenantId(), context.siteIds(), session));
            log.info("event=ocpp.connection.open cp={} device={}",
                    OcppLogSanitizer.cpId(context.chargePointId()), context.deviceId());
        } finally {
            TenantContext.clear();
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        OcppContext context = contextOf(session);
        if (context == null) {
            closeQuietly(session, CloseStatus.SERVER_ERROR);
            return;
        }
        restoreContext(context);
        String messageId = "";
        try {
            String payload = message.getPayload();
            // 复审 3.3：按 UTF-8 字节数校验（payload.length() 是 UTF-16 字符数，多字节帧可达约 3× 上限）
            if (payload == null || payload.getBytes(StandardCharsets.UTF_8).length > properties.getMaxFrameBytes()) {
                sendError(session, messageId, OcppErrorMapper.FORMAT_ERROR, REASON_FRAME_TOO_LARGE);
                closeQuietly(session, new CloseStatus(CLOSE_MESSAGE_TOO_BIG, REASON_FRAME_TOO_LARGE));
                return;
            }
            OcppMessage msg;
            try {
                msg = OcppMessage.parse(payload);
            } catch (Exception e) {
                OcppErrorMapper.MappedError mapped = OcppErrorMapper.map(e);
                sendError(session, messageId, mapped.code(), mapped.description());
                return;
            }
            messageId = msg.messageId();
            switch (msg.type()) {
                case OcppMessage.CALL -> handleCall(msg, context, session);
                case OcppMessage.CALLRESULT ->
                        registry.complete(msg.messageId(), msg.payload(), null, null);
                case OcppMessage.CALLERROR ->
                        registry.complete(msg.messageId(), msg.payload(), msg.errorCode(), msg.errorDescription());
                default -> log.debug("event=ocpp.frame.ignored cp={} type={}",
                        OcppLogSanitizer.cpId(context.chargePointId()), msg.type());
            }
        } catch (Exception e) {
            OcppErrorMapper.MappedError mapped = OcppErrorMapper.map(e);
            log.warn("event=ocpp.frame.failed cp={} msg={} code={}",
                    OcppLogSanitizer.cpId(context.chargePointId()), messageId, mapped.code());
            sendError(session, messageId, mapped.code(), mapped.description());
        } finally {
            TenantContext.clear();
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        TenantContext.clear();
        OcppContext context = contextOf(session);
        if (context != null) {
            registry.unregister(context.chargePointId());
            log.info("event=ocpp.connection.close cp={} status={}",
                    OcppLogSanitizer.cpId(context.chargePointId()), status.getCode());
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        TenantContext.clear();
        OcppContext context = contextOf(session);
        log.warn("event=ocpp.transport.error cp={} cause={}",
                context == null ? "" : OcppLogSanitizer.cpId(context.chargePointId()),
                exception == null ? "unknown" : exception.getClass().getSimpleName());
        closeQuietly(session, CloseStatus.SERVER_ERROR);
    }

    /**
     * 单个 CALL 的完整处理链：schema → 幂等 → 分发 → 回填 → 应答。
     *
     * @param msg     OCPP CALL 帧
     * @param ctx     会话上下文
     * @param session WebSocket 会话
     */
    private void handleCall(OcppMessage msg, OcppContext ctx, WebSocketSession session) {
        String messageId = msg.messageId();
        try {
            schemaValidator.validateRequest(msg.action(), msg.payload());
        } catch (Exception e) {
            OcppErrorMapper.MappedError mapped = OcppErrorMapper.map(e);
            sendError(session, messageId, mapped.code(), mapped.description());
            return;
        }

        JsonNode cached = receiptService.findCached(ctx.tenantId(), ctx.chargePointId(), messageId);
        if (cached != null) {
            log.info("event=ocpp.call.replayed cp={} msg={} action={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), messageId, msg.action());
            sendResult(session, messageId, cached);
            return;
        }
        if (!receiptService.reserve(ctx, messageId, msg.action())) {
            JsonNode waited = waitForCached(ctx, messageId);
            if (waited == null) {
                // 复审 M-01/B-01：占位仍是 PENDING，不能保证对方会完成；回可重试 CALLERROR，
                // 让桩稍后用同一 messageId 重发（对方完成则命中缓存重放，对方失败清占位则重新 dispatch），
                // 而非终态「duplicate in progress」拒绝。
                log.warn("event=ocpp.call.pending cp={} msg={} action={}",
                        OcppLogSanitizer.cpId(ctx.chargePointId()), messageId, msg.action());
                sendError(session, messageId, OcppErrorMapper.INTERNAL_ERROR, REASON_RETRYABLE_PENDING);
                return;
            }
            sendResult(session, messageId, waited);
            return;
        }

        try {
            JsonNode response = dispatcher.dispatch(ctx, msg.action(), msg.payload());
            JsonNode payload = response == null ? objectMapper.createObjectNode() : response;
            receiptService.complete(ctx.tenantId(), ctx.chargePointId(), messageId, payload);
            sendResult(session, messageId, payload);
        } catch (Exception e) {
            // 复审 B-01/M-01：dispatch 异常（含计费失败）或 complete 失败都必须释放占位，
            // 否则 response_json 永为 NULL、桩同 messageId 重试会被 waitForCached 卡住直到 7 天 purge。
            // 只删 PENDING 占位，绝不删已完成回执；清理失败不掩盖原始异常。
            try {
                receiptService.deleteReservation(ctx.tenantId(), ctx.chargePointId(), messageId);
            } catch (Exception cleanup) {
                log.warn("event=ocpp.receipt.cleanup.failed cp={} msg={} cause={}",
                        OcppLogSanitizer.cpId(ctx.chargePointId()), messageId,
                        cleanup.getClass().getSimpleName());
            }
            OcppErrorMapper.MappedError mapped = OcppErrorMapper.map(e);
            log.warn("event=ocpp.call.failed cp={} msg={} action={} code={} reason={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), messageId, msg.action(),
                    mapped.code(), OcppLogSanitizer.excerpt(mapped.description(), 200));
            // 计费失败不再写成功 CALLRESULT：回 CALLERROR 且不缓存成功回执
            sendError(session, messageId, mapped.code(), mapped.description());
        }
    }

    /**
     * 幂等占位冲突方轮询缓存：最多 3 次 × 100ms，拿不到绝不执行第二次副作用。
     *
     * <p>复审 M-01：超时不回终态拒绝，由端点回「可重试」CALLERROR（InternalError），
     * 桩稍后用同一 messageId 重发——对方完成则命中缓存重放，对方失败清占位则重新 dispatch。</p>
     *
     * @param ctx     会话上下文
     * @param messageId messageId
     * @return 缓存响应 payload；超时返回 null（交由端点回可重试错误）
     */
    private JsonNode waitForCached(OcppContext ctx, String messageId) {
        for (int i = 0; i < CACHE_POLL_TIMES; i++) {
            try {
                Thread.sleep(CACHE_POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            JsonNode cached = receiptService.findCached(ctx.tenantId(), ctx.chargePointId(), messageId);
            if (cached != null) {
                return cached;
            }
        }
        return null;
    }

    /** 从 attributes 读取握手期生成的上下文；只读 OcppContext，不信任消息内容。 */
    private OcppContext contextOf(WebSocketSession session) {
        Object attribute = session.getAttributes().get(OcppContext.SESSION_ATTRIBUTE);
        return attribute instanceof OcppContext context ? context : null;
    }

    /** 恢复租户上下文（每条消息成对 clear）。 */
    private void restoreContext(OcppContext context) {
        TenantContext.clear();
        TenantContext.setTenantId(context.tenantId());
        TenantContext.setUserId(null);
        TenantContext.setCrossTenant(false);
        TenantContext.setVisibleSiteIds(context.siteIds() == null ? Set.of() : context.siteIds());
    }

    /** 发送 CALLRESULT 帧。 */
    private void sendResult(WebSocketSession session, String messageId, JsonNode payload) {
        sendText(session, OcppMessage.callResult(messageId, payload).serialize());
    }

    /** 发送 CALLERROR 帧；错误描述一律脱敏且限长。 */
    private void sendError(WebSocketSession session, String messageId, String code, String description) {
        String safe = OcppLogSanitizer.excerpt(description, 512);
        sendText(session, OcppMessage.callError(messageId, code, safe).serialize());
    }

    /** WebSocketSession.sendMessage 非线程安全（T04 远程命令跨线程发送）：按 session 串行化。 */
    private void sendText(WebSocketSession session, String frame) {
        try {
            synchronized (session) {
                session.sendMessage(new TextMessage(frame));
            }
        } catch (Exception e) {
            log.warn("event=ocpp.frame.send.failed cp={} cause={}",
                    OcppLogSanitizer.cpId(session.getId()), e.getClass().getSimpleName());
        }
    }

    /** 关闭连接但不让关闭失败影响主链路。 */
    private void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            session.close(status);
        } catch (Exception e) {
            log.debug("event=ocpp.connection.close.failed cause={}", e.getClass().getSimpleName());
        }
    }
}
