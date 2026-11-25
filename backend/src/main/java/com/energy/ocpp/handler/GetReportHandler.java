package com.energy.ocpp.handler;

import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * GetReport（🟡 合法应答 + 审计）：按 GetReportResponse schema 回空报告（Accepted）。
 *
 * <p>设备配置报表持久化是待扩展项。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GetReportHandler implements OcppRequestHandler {

    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "GetReport";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        log.info("event=ocpp.report.get cp={} requestId={} components={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppRequestHandler.intValue(payload, "requestId", 0),
                payload.path("componentVariable").isArray() ? payload.path("componentVariable").size() : 0);
        ObjectNode response = objectMapper.createObjectNode();
        response.put("status", "Accepted");
        return response;
    }
}
