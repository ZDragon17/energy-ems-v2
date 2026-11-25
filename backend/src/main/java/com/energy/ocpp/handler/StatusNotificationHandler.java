package com.energy.ocpp.handler;

import com.energy.common.exception.BusinessException;
import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.mapper.OcppConnectorMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * StatusNotification（✅ 完整）：connectorId ≥ 1，落枪口状态/错误码/当前事务。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StatusNotificationHandler implements OcppRequestHandler {

    private static final String DEFAULT_ERROR_CODE = "NoError";

    private final OcppConnectorMapper connectorMapper;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "StatusNotification";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        int connectorId = OcppRequestHandler.intValue(payload, "connectorId", 0);
        if (connectorId < 1) {
            throw new BusinessException(400, "connectorId 必须 ≥ 1");
        }
        String status = OcppRequestHandler.text(payload, "connectorStatus");
        String errorCode = OcppRequestHandler.text(payload, "errorCode");
        if (errorCode == null || errorCode.isBlank()) {
            errorCode = DEFAULT_ERROR_CODE;
        }
        String transactionId = OcppRequestHandler.text(payload, "transactionId");

        connectorMapper.upsertStatus(ctx.tenantId(), ctx.chargePointId(), connectorId,
                status, errorCode, transactionId);
        log.info("event=ocpp.connector.status cp={} connector={} status={} error={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()), connectorId,
                OcppLogSanitizer.excerpt(status, 32), OcppLogSanitizer.excerpt(errorCode, 32));
        return objectMapper.createObjectNode();
    }
}
