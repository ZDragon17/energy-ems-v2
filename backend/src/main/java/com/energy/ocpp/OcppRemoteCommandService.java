package com.energy.ocpp;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.service.DeviceInstanceService;
import com.energy.ocpp.config.OcppProperties;
import com.energy.ocpp.entity.OcppChargePoint;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CSMS → 桩远程命令：统一的 CALL 发送 / pending 配对 / 超时与 CALLERROR 映射。
 *
 * <p>会话亲和：只在本实例注册表里找连接；多实例部署需靠网关 ip_hash 或外部路由，
 * 本期不实现跨实例命令转发。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OcppRemoteCommandService {

    /** TriggerMessage 本期白名单（§5.2）。 */
    public static final Set<String> TRIGGER_WHITELIST = Set.of(
            "BootNotification", "Heartbeat", "StatusNotification", "MeterValues");

    private static final Set<String> RESET_TYPES = Set.of("Immediate", "OnIdle");
    private static final Set<String> AVAILABILITY_STATUSES = Set.of("Operative", "Inoperative");

    private final OcppSessionRegistry registry;
    private final OcppChargePointMapper chargePointMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final OcppProperties properties;
    private final ObjectMapper objectMapper;

    /**
     * 统一发送入口：解析在线会话 → 登记 pending → 发 CALL → 等待应答。
     *
     * @param deviceId 目标设备ID
     * @param action   OCPP Action
     * @param payload  Request payload
     * @param timeout  等待时长；null/非正数时取配置默认值
     * @return 桩应答 payload
     */
    public JsonNode send(Long deviceId, String action, JsonNode payload, Duration timeout) {
        OcppSessionRegistry.Session session = resolveOnline(deviceId);
        String messageId = UUID.randomUUID().toString();
        CompletableFuture<JsonNode> future = registry.await(messageId);
        try {
            OcppMessage call = OcppMessage.call(messageId, action, payload);
            try {
                synchronized (session.socket()) {
                    session.socket().sendMessage(new TextMessage(call.serialize()));
                }
            } catch (IOException e) {
                throw new BusinessException(502, "远程命令下发失败: " + action);
            }
            audit(session, action, payload, "sent");

            Duration effective = timeout == null || timeout.isZero() || timeout.isNegative()
                    ? Duration.ofMillis(properties.getCommandTimeoutMs()) : timeout;
            try {
                JsonNode response = future.get(effective.toMillis(), TimeUnit.MILLISECONDS);
                audit(session, action, response, "responded");
                return response;
            } catch (TimeoutException e) {
                throw new BusinessException(504, "充电桩应答超时: " + action);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IllegalStateException && cause.getMessage() != null
                        && cause.getMessage().startsWith("OCPP CALLERROR ")) {
                    // registry.complete 对 CALLERROR 以异常完成；错误码/描述原样回运维，脱敏后限长
                    throw new BusinessException(502, OcppLogSanitizer.excerpt(cause.getMessage(), 256));
                }
                throw new BusinessException(502, "充电桩处理命令失败: " + action);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException(500, "远程命令等待被中断");
            }
        } finally {
            // 无论成功/失败/超时都清理 pending，防止内存泄漏与串帧
            registry.removePending(messageId);
        }
    }

    /** 默认超时（配置 energy.ocpp.command-timeout-ms）。 */
    public JsonNode send(Long deviceId, String action, JsonNode payload) {
        return send(deviceId, action, payload, Duration.ofMillis(properties.getCommandTimeoutMs()));
    }

    /**
     * RequestStartTransaction：remoteStartId 必填，idToken 用 Central 类型。
     *
     * @param deviceId 设备ID
     * @param p        请求体（remoteStartId / evseId / idToken）
     * @return 桩应答
     */
    public JsonNode requestStartTransaction(Long deviceId, JsonNode p) {
        ObjectNode request = objectMapper.createObjectNode();
        if (p == null || !p.hasNonNull("remoteStartId")) {
            throw new BusinessException(400, "remoteStartId 必填");
        }
        request.set("remoteStartId", p.get("remoteStartId"));
        int evseId = p.path("evseId").asInt(1);
        if (evseId < 1) {
            throw new BusinessException(400, "evseId 必须 ≥ 1");
        }
        request.put("evseId", evseId);
        String token = p.path("idToken").asText(null);
        ObjectNode idToken = request.putObject("idToken");
        idToken.put("idToken", token == null || token.isBlank() ? "ANONYMOUS" : token);
        idToken.put("type", "Central");
        return send(deviceId, "RequestStartTransaction", request);
    }

    /** RequestStopTransaction：按 transactionId 停。 */
    public JsonNode requestStopTransaction(Long deviceId, String transactionId) {
        if (transactionId == null || transactionId.isBlank()) {
            throw new BusinessException(400, "transactionId 必填");
        }
        ObjectNode request = objectMapper.createObjectNode();
        request.put("transactionId", transactionId);
        return send(deviceId, "RequestStopTransaction", request);
    }

    /** ChangeAvailability：Operative / Inoperative。 */
    public JsonNode changeAvailability(Long deviceId, JsonNode p) {
        String status = p == null ? null : p.path("operationalStatus").asText(null);
        if (status == null || !AVAILABILITY_STATUSES.contains(status)) {
            throw new BusinessException(400, "operationalStatus 仅支持 Operative / Inoperative");
        }
        ObjectNode request = objectMapper.createObjectNode();
        request.put("operationalStatus", status);
        int evseId = p.path("evseId").asInt(1);
        request.putObject("evse").put("id", evseId);
        if (p.hasNonNull("connectorId")) {
            request.withObject("evse").put("connectorId", p.get("connectorId").asInt());
        }
        return send(deviceId, "ChangeAvailability", request);
    }

    /** Reset：Immediate / OnIdle（高危操作由 Controller 强制 admin + 审计）。 */
    public JsonNode reset(Long deviceId, String type) {
        if (type == null || !RESET_TYPES.contains(type)) {
            throw new BusinessException(400, "type 仅支持 Immediate / OnIdle");
        }
        ObjectNode request = objectMapper.createObjectNode();
        request.put("type", type);
        return send(deviceId, "Reset", request);
    }

    /** UnlockConnector：设计签名（evseId 默认 1）。 */
    public JsonNode unlockConnector(Long deviceId, int connectorId) {
        return unlockConnector(deviceId, connectorId, 1);
    }

    /** UnlockConnector：connectorId ≥ 1。 */
    public JsonNode unlockConnector(Long deviceId, int connectorId, int evseId) {
        if (connectorId < 1 || evseId < 1) {
            throw new BusinessException(400, "evseId / connectorId 必须 ≥ 1");
        }
        ObjectNode request = objectMapper.createObjectNode();
        request.put("evseId", evseId);
        request.put("connectorId", connectorId);
        return send(deviceId, "UnlockConnector", request);
    }

    /** TriggerMessage：非白名单直接拒绝，不发帧。 */
    public JsonNode triggerMessage(Long deviceId, String requestedMessage) {
        if (requestedMessage == null || !TRIGGER_WHITELIST.contains(requestedMessage)) {
            throw new BusinessException(400, "requestedMessage 不在白名单: " + requestedMessage);
        }
        ObjectNode request = objectMapper.createObjectNode();
        request.put("requestedMessage", requestedMessage);
        return send(deviceId, "TriggerMessage", request);
    }

    /** ClearCache（高危操作由 Controller 强制 admin + 审计）。 */
    public JsonNode clearCache(Long deviceId) {
        return send(deviceId, "ClearCache", objectMapper.createObjectNode());
    }

    /** 按 deviceId 找桩并确认在线。 */
    private OcppSessionRegistry.Session resolveOnline(Long deviceId) {
        if (deviceId == null) {
            throw new BusinessException(400, "deviceId 必填");
        }
        // device 归属由 Controller 的 getById + requireSiteVisible 校验；这里只做在线判定
        deviceInstanceService.getById(deviceId);
        OcppChargePoint cp = chargePointMapper.selectOne(
                new LambdaQueryWrapper<OcppChargePoint>().eq(OcppChargePoint::getDeviceId, deviceId));
        if (cp == null) {
            throw new BusinessException(404, "设备未绑定充电桩");
        }
        OcppSessionRegistry.Session session = registry.get(cp.getChargePointId());
        if (session == null || !registry.isOnline(cp.getChargePointId())) {
            throw new BusinessException(409, "充电桩离线: " + cp.getChargePointId());
        }
        return session;
    }

    /** 远程命令审计：只记操作人、动作与 payload 摘要，不记原文/密钥。 */
    private void audit(OcppSessionRegistry.Session session, String action, JsonNode payload, String stage) {
        String operator = "unknown";
        try {
            if (StpUtil.isLogin()) {
                operator = String.valueOf(StpUtil.getLoginId());
            }
        } catch (RuntimeException ignored) {
            // 系统内部触发（无登录态）时保留 unknown
        }
        log.info("event=ocpp.command cp={} action={} stage={} operator={} payloadHash={}",
                OcppLogSanitizer.cpId(session.chargePointId()), action, stage,
                OcppLogSanitizer.excerpt(operator, 64),
                OcppLogSanitizer.digest(payload == null ? "" : payload.toString()));
    }
}
