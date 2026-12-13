package com.energy.ocpp;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OCPP CSMS 会话注册表：充电桩 WebSocket 会话 + 服务端远程命令的 messageId 应答配对。
 *
 * <p>远程命令要求会话亲和——命令只能由持有该桩连接的实例发出。多实例部署时
 * 需 broker/Kafka 把命令路由到持有实例（见 docs/PROTOCOL-STANDARDS.md 限制章节），
 * 本注册表只维护本实例会话，不跨实例假装有连接。</p>
 */
@Component
public class OcppSessionRegistry {

    public record Session(String chargePointId, Long deviceId, Long tenantId,
                          Set<Long> siteIds, WebSocketSession socket) {
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<com.fasterxml.jackson.databind.JsonNode>> pending =
            new ConcurrentHashMap<>();

    public void register(Session session) {
        sessions.put(session.chargePointId(), session);
    }

    public Session unregister(String chargePointId) {
        return sessions.remove(chargePointId);
    }

    public Session get(String chargePointId) {
        return sessions.get(chargePointId);
    }

    public boolean isOnline(String chargePointId) {
        Session s = sessions.get(chargePointId);
        return s != null && s.socket().isOpen();
    }

    /** 登记等待中的远程命令应答；超时由调用方 removePending 清理。 */
    public CompletableFuture<com.fasterxml.jackson.databind.JsonNode> await(String messageId) {
        CompletableFuture<com.fasterxml.jackson.databind.JsonNode> future = new CompletableFuture<>();
        pending.put(messageId, future);
        return future;
    }

    /** 收到 CALLRESULT/CALLERROR 时唤醒等待方；CALLERROR 以异常完成。 */
    public void complete(String messageId, com.fasterxml.jackson.databind.JsonNode payload,
                         String errorCode, String errorDescription) {
        CompletableFuture<com.fasterxml.jackson.databind.JsonNode> future = pending.remove(messageId);
        if (future == null) {
            return;
        }
        if (errorCode != null) {
            future.completeExceptionally(new IllegalStateException(
                    "OCPP CALLERROR " + errorCode + ": " + errorDescription));
        } else {
            future.complete(payload);
        }
    }

    public void removePending(String messageId) {
        pending.remove(messageId);
    }

    /** 等待应答（供远程命令同步 API 使用） */
    public com.fasterxml.jackson.databind.JsonNode awaitResult(String messageId, Duration timeout)
            throws Exception {
        CompletableFuture<com.fasterxml.jackson.databind.JsonNode> future = await(messageId);
        return future.get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
    }
}
