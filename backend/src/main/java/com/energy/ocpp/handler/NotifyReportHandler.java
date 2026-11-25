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
 * NotifyReport（🟡 合法应答 + 审计）：reportData 只记条数与 hash，不整包入库（防大帧）。
 *
 * <p>结构化报表入库是待扩展项。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotifyReportHandler implements OcppRequestHandler {

    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "NotifyReport";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        JsonNode reportData = payload.path("reportData");
        int count = reportData.isArray() ? reportData.size() : 0;
        log.info("event=ocpp.report.notify cp={} requestId={} seq={} tbc={} items={} dataHash={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppRequestHandler.intValue(payload, "requestId", 0),
                OcppRequestHandler.intValue(payload, "seqNo", 0),
                payload.path("tbc").asBoolean(false),
                count,
                OcppLogSanitizer.digest(reportData.toString()));
        return objectMapper.createObjectNode();
    }
}
