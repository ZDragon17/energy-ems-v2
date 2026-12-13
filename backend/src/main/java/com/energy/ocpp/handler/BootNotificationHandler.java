package com.energy.ocpp.handler;

import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.service.DeviceInstanceService;
import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppErrorMapper;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.config.OcppProperties;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * BootNotification（✅ 完整）：SN 绑定校验 + 桩状态 upsert + 设备在线状态刷新。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BootNotificationHandler implements OcppRequestHandler {

    private final OcppChargePointMapper chargePointMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final OcppProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "BootNotification";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        DeviceInstance device = deviceInstanceService.getBySn(ctx.sn());
        // 禁止持 A 桩 Key 抢注 B：SN 必须等于握手绑定快照
        if (device == null || !ctx.sn().equals(OcppRequestHandler.text(payload.path("chargingStation"), "serialNumber"))) {
            throw OcppErrorMapper.security("serial mismatch");
        }
        JsonNode station = payload.path("chargingStation");
        String vendor = OcppRequestHandler.text(station, "vendorName");
        String model = OcppRequestHandler.text(station, "model");
        String serial = OcppRequestHandler.text(station, "serialNumber");
        String firmware = OcppRequestHandler.text(station, "firmwareVersion");
        String reason = OcppRequestHandler.text(payload, "reason");
        Long siteId = ctx.siteIds() == null || ctx.siteIds().isEmpty()
                ? null : ctx.siteIds().iterator().next();

        chargePointMapper.upsertBoot(ctx.tenantId(), siteId, ctx.deviceId(), ctx.chargePointId(),
                vendor, model, serial, firmware, LocalDateTime.now(ZoneOffset.UTC));

        DeviceInstance online = new DeviceInstance();
        online.setId(device.getId());
        online.setStatus("online");
        online.setUpdateTime(LocalDateTime.now(ZoneOffset.UTC));
        deviceInstanceMapper.updateById(online);

        log.info("event=ocpp.boot cp={} device={} reason={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()), ctx.deviceId(),
                OcppLogSanitizer.excerpt(reason, 32));

        ObjectNode response = objectMapper.createObjectNode();
        response.put("status", "Accepted");
        response.put("currentTime", OcppRequestHandler.utcNow());
        response.put("interval", properties.getHeartbeatIntervalSec());
        return response;
    }
}
