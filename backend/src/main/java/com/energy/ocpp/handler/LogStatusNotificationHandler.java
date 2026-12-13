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
 * LogStatusNotification（🟡 合法应答 + 审计）：记录日志状态与 requestId。
 *
 * <p>日志上传链路是待扩展项。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LogStatusNotificationHandler implements OcppRequestHandler {

    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "LogStatusNotification";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        log.info("event=ocpp.log.status cp={} status={} requestId={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppLogSanitizer.excerpt(OcppRequestHandler.text(payload, "status"), 32),
                OcppRequestHandler.intValue(payload, "requestId", 0));
        return objectMapper.createObjectNode();
    }
}
