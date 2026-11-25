package com.energy.ocpp;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import com.energy.ocpp.entity.OcppChargePoint;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * OCPP 远程命令 API：{@code /api/ocpp/charge-points/{cpId}/commands/**}。
 *
 * <p>全部写接口强制 admin（SUPER_ADMIN/admin），站点严格守卫；桩离线由服务层回 409，
 * 超时 504、桩 CALLERROR 502。Reset / ClearCache / UnlockConnector 的二次确认由前端做，
 * 后端强制角色 + 审计。</p>
 */
@RestController
@RequestMapping("/api/ocpp/charge-points/{cpId}/commands")
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequiredArgsConstructor
public class OcppCommandController {

    private final OcppRemoteCommandService commands;
    private final OcppVariableService variables;
    private final OcppChargePointMapper chargePointMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final ObjectMapper objectMapper;

    /** 远程启动请求。 */
    @Data
    public static class StartRequest {
        private long remoteStartId;
        private int evseId = 1;
        private String idToken;
    }

    /** 远程停止请求。 */
    @Data
    public static class StopRequest {
        private String transactionId;
    }

    /** 可用性变更请求。 */
    @Data
    public static class AvailabilityRequest {
        private String operationalStatus;
        private Integer evseId = 1;
        private Integer connectorId;
    }

    /** 复位请求。 */
    @Data
    public static class ResetRequest {
        private String type;
    }

    /** 解锁枪口请求。 */
    @Data
    public static class UnlockRequest {
        private int evseId = 1;
        private int connectorId;
    }

    /** 触发器请求。 */
    @Data
    public static class TriggerRequest {
        private String requestedMessage;
    }

    @PostMapping("/start")
    public Result<JsonNode> start(@PathVariable String cpId, @RequestBody StartRequest req) {
        return Result.success(commands.requestStartTransaction(requireDeviceId(cpId), objectMapper.valueToTree(req)));
    }

    @PostMapping("/stop")
    public Result<JsonNode> stop(@PathVariable String cpId, @RequestBody StopRequest req) {
        return Result.success(commands.requestStopTransaction(requireDeviceId(cpId), req.getTransactionId()));
    }

    @PostMapping("/change-availability")
    public Result<JsonNode> changeAvailability(@PathVariable String cpId, @RequestBody AvailabilityRequest req) {
        return Result.success(commands.changeAvailability(requireDeviceId(cpId), objectMapper.valueToTree(req)));
    }

    @PostMapping("/reset")
    public Result<JsonNode> reset(@PathVariable String cpId, @RequestBody ResetRequest req) {
        return Result.success(commands.reset(requireDeviceId(cpId), req.getType()));
    }

    @PostMapping("/unlock-connector")
    public Result<JsonNode> unlockConnector(@PathVariable String cpId, @RequestBody UnlockRequest req) {
        return Result.success(commands.unlockConnector(requireDeviceId(cpId),
                req.getConnectorId(), req.getEvseId()));
    }

    @PostMapping("/trigger-message")
    public Result<JsonNode> triggerMessage(@PathVariable String cpId, @RequestBody TriggerRequest req) {
        String message = req.getRequestedMessage();
        if (message == null || !OcppRemoteCommandService.TRIGGER_WHITELIST.contains(message)) {
            // REST 400，不发帧（设计 §5.2）
            throw new BusinessException(400, "requestedMessage 仅支持 BootNotification/Heartbeat/StatusNotification/MeterValues");
        }
        return Result.success(commands.triggerMessage(requireDeviceId(cpId), message));
    }

    @PostMapping("/clear-cache")
    public Result<JsonNode> clearCache(@PathVariable String cpId) {
        return Result.success(commands.clearCache(requireDeviceId(cpId)));
    }

    @PostMapping("/get-variables")
    public Result<JsonNode> getVariables(@PathVariable String cpId, @RequestBody JsonNode request) {
        return Result.success(variables.getVariables(requireDeviceId(cpId), request));
    }

    @PostMapping("/set-variables")
    public Result<JsonNode> setVariables(@PathVariable String cpId, @RequestBody JsonNode request) {
        return Result.success(variables.setVariables(requireDeviceId(cpId), request));
    }

    /** 桩→设备→站点归属校验：跨站点一律 403。 */
    private Long requireDeviceId(String cpId) {
        OcppChargePoint cp = chargePointMapper.selectOne(
                new LambdaQueryWrapper<OcppChargePoint>().eq(OcppChargePoint::getChargePointId, cpId));
        if (cp == null) {
            throw new BusinessException(404, "充电桩未绑定: " + cpId);
        }
        DeviceInstance device = deviceInstanceService.getById(cp.getDeviceId());
        if (device == null) {
            throw new BusinessException(404, "绑定设备不存在");
        }
        TenantContext.requireSiteVisible(device.getSiteId());
        return device.getId();
    }
}
