package com.energy.ocpp.handler;

import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * FirmwareStatusNotification（🟡 合法应答 + 审计）：带固件版本时刷新版本，状态只记日志。
 *
 * <p>固件升级流水线是待扩展项。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FirmwareStatusNotificationHandler implements OcppRequestHandler {

    private final OcppChargePointMapper chargePointMapper;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "FirmwareStatusNotification";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        String status = OcppRequestHandler.text(payload, "status");
        String version = OcppRequestHandler.text(payload, "firmwareVersion");
        if (version != null && !version.isBlank()) {
            chargePointMapper.updateFirmwareVersion(ctx.chargePointId(), version);
        }
        log.info("event=ocpp.firmware.status cp={} status={} version={} requestId={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppLogSanitizer.excerpt(status, 32),
                OcppLogSanitizer.excerpt(version, 64),
                OcppRequestHandler.intValue(payload, "requestId", 0));
        return objectMapper.createObjectNode();
    }
}
