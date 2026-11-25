package com.energy.ocpp.handler;

import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * SecurityEventNotification（🟡 合法应答 + 审计）：只记类型/时间与技术信息 hash。
 *
 * <p>payload.techInfo 可能含敏感信息，禁止原文落日志或库；
 * 结构化安全事件入库是待扩展项。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecurityEventNotificationHandler implements OcppRequestHandler {

    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "SecurityEventNotification";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        logSecurity(ctx, payload);
        return objectMapper.createObjectNode();
    }

    /** 审计日志：只保留固定长度摘要与 hash。 */
    private void logSecurity(OcppContext ctx, JsonNode payload) {
        log.info("event=ocpp.security cp={} type={} timestamp={} techHash={}",
                        OcppLogSanitizer.cpId(ctx.chargePointId()),
                        OcppLogSanitizer.excerpt(OcppRequestHandler.text(payload, "type"), 64),
                        OcppLogSanitizer.excerpt(OcppRequestHandler.text(payload, "timestamp"), 36),
                        OcppLogSanitizer.digest(OcppRequestHandler.text(payload, "techInfo")));
    }
}
