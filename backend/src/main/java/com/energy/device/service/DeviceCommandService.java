package com.energy.device.service;

import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.device.dto.CommandFrame;
import com.energy.device.dto.CommandRequest;
import com.energy.device.entity.DeviceCommandLog;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceCommandLogMapper;
import io.micrometer.observation.annotation.Observed;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 远程下发命令服务：校验设备在线 → 经协议层编码 → 写日志 → 通过 MQTT 真实下发。
 *
 * <p>下行报文由 {@link CommandEncoder} 按设备协议编码（协议内核实现
 * ProtocolRegistryEncoder 适配 ProtocolRegistry，M2.1：MQTT 设备发 JSON、
 * Modbus 设备发带 CRC 的二进制帧），投递由 {@link CommandTransmitter} 完成
 * （MQTT 实现 MqttCommandTransmitter）。device 域不直接依赖协议内核与传输实现
 * （依赖反转消解 device→iot 环）。MQTT 发布失败即时把指令日志置 failed
 * （永久 pending 会让运维误以为设备只是回得慢）。</p>
 */
@Slf4j
@Service
public class DeviceCommandService {

    private final DeviceCommandLogMapper commandLogMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final CommandEncoder commandEncoder;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final BusinessMetrics metrics;

    @Autowired(required = false)
    private CommandTransmitter commandTransmitter;

    public DeviceCommandService(DeviceCommandLogMapper commandLogMapper,
                                DeviceInstanceService deviceInstanceService,
                                CommandEncoder commandEncoder,
                                com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                                BusinessMetrics metrics) {
        this.commandLogMapper = commandLogMapper;
        this.deviceInstanceService = deviceInstanceService;
        this.commandEncoder = commandEncoder;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    /**
     * 下发命令：校验设备在线 → 协议编码 → 写日志 → MQTT 发布。
     *
     * <p>编码在日志落库前执行：设备协议未注册等编码失败直接抛业务异常，
     * 不留悬挂的 pending 日志。requestId 用 UUID（日志ID此时还未生成）。</p>
     *
     * @param deviceId 设备ID
     * @param req      命令请求
     * @return 落库后的日志ID
     */
    @Observed(name = "energy.command.send")
    public Long sendCommand(Long deviceId, CommandRequest req) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        if (!"online".equals(device.getStatus())) {
            metrics.commandSent("rejected");
            throw new BusinessException("设备当前不在线，禁止下发: " + device.getStatus());
        }

        // 协议层编码（失败即抛，未落日志）；Modbus 设备在此获得合法 CRC 帧
        byte[] payload = commandEncoder.encode(device.getProtocol(),
                new CommandFrame(device.getSn(), req.getFunctionCode(),
                        parseParams(req.getParams()),
                        java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                        device.getProductId()));

        DeviceCommandLog cmdLog = new DeviceCommandLog();
        cmdLog.setDeviceId(deviceId);
        cmdLog.setTenantId(device.getTenantId());
        cmdLog.setFunctionCode(req.getFunctionCode());
        cmdLog.setParams(req.getParams());
        cmdLog.setResult("pending");
        cmdLog.setOperatorId(com.energy.common.context.TenantContext.getUserId());
        commandLogMapper.insert(cmdLog);

        // 通过 MQTT 真实下发到设备；发布失败即时置 failed（logId 已生成，不重抛）
        if (commandTransmitter != null) {
            try {
                commandTransmitter.sendEncoded(device.getSn(), payload);
                metrics.commandSent("success");
            } catch (Exception e) {
                log.error("mqtt publish command failed, deviceId={}, logId={}",
                        deviceId, cmdLog.getId(), e);
                metrics.commandSent("failed");
                markFailed(cmdLog);
            }
        } else {
            log.warn("mqtt gateway not available, command only logged, deviceId={}, logId={}",
                    deviceId, cmdLog.getId());
            metrics.commandSent("failed");
            markFailed(cmdLog);
        }
        return cmdLog.getId();
    }

    /** 发布不可达时把指令日志置 failed，避免永久 pending */
    private void markFailed(DeviceCommandLog cmdLog) {
        cmdLog.setResult("failed");
        commandLogMapper.updateById(cmdLog);
    }

    /** 参数 JSON 字符串 → Map；空串/null 视为无参，非法 JSON 直接拒绝（防下发半截参数） */
    private Map<String, Object> parseParams(String params) {
        if (params == null || params.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(params,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
        } catch (Exception e) {
            throw new BusinessException("命令参数必须是 JSON 对象: " + e.getMessage());
        }
    }
}
