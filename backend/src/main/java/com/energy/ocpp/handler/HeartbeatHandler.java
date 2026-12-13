package com.energy.ocpp.handler;

import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * Heartbeat（✅ 完整）：刷新 device_instance.last_heartbeat 与 ocpp_charge_point.heartbeat_at。
 */
@Component
@RequiredArgsConstructor
public class HeartbeatHandler implements OcppRequestHandler {

    private final DeviceInstanceMapper deviceInstanceMapper;
    private final OcppChargePointMapper chargePointMapper;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "Heartbeat";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        deviceInstanceMapper.refreshHeartbeat(ctx.sn(), now);
        chargePointMapper.refreshHeartbeat(ctx.chargePointId(), now);

        ObjectNode response = objectMapper.createObjectNode();
        response.put("currentTime", OcppRequestHandler.utcNow());
        return response;
    }
}
