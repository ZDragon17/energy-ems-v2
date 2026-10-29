package com.energy.device.service;

import com.energy.common.exception.BusinessException;
import com.energy.device.dto.CommandRequest;
import com.energy.device.entity.DeviceCommandLog;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceCommandLogMapper;
import com.energy.iot.mqtt.MqttOutboundGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 远程下发命令服务：校验设备在线 → 写日志 → 通过 MQTT 真实下发。
 *
 * <p>MQTT 发布失败只记 error 日志，不影响 device_command_log 落库主流程。</p>
 */
@Slf4j
@Service
public class DeviceCommandService {

    private final DeviceCommandLogMapper commandLogMapper;
    private final DeviceInstanceService deviceInstanceService;

    @Autowired(required = false)
    private MqttOutboundGateway mqttOutboundGateway;

    public DeviceCommandService(DeviceCommandLogMapper commandLogMapper,
                                DeviceInstanceService deviceInstanceService) {
        this.commandLogMapper = commandLogMapper;
        this.deviceInstanceService = deviceInstanceService;
    }

    /**
     * 下发命令：校验设备在线 → 写日志 → MQTT 发布。
     *
     * @param deviceId 设备ID
     * @param req      命令请求
     * @return 落库后的日志ID
     */
    public Long sendCommand(Long deviceId, CommandRequest req) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        if (!"online".equals(device.getStatus())) {
            throw new BusinessException("设备当前不在线，禁止下发: " + device.getStatus());
        }

        DeviceCommandLog cmdLog = new DeviceCommandLog();
        cmdLog.setDeviceId(deviceId);
        cmdLog.setTenantId(device.getTenantId());
        cmdLog.setFunctionCode(req.getFunctionCode());
        cmdLog.setParams(req.getParams());
        cmdLog.setResult("pending");
        cmdLog.setOperatorId(com.energy.common.context.TenantContext.getUserId());
        commandLogMapper.insert(cmdLog);

        // 通过 MQTT 真实下发到设备；EMQX 未连时网关内部已 catch，不影响主流程
        if (mqttOutboundGateway != null) {
            try {
                mqttOutboundGateway.sendCommand(device.getSn(), req.getFunctionCode(), req.getParams());
            } catch (Exception e) {
                log.error("mqtt publish command after log failed, deviceId={}, logId={}",
                        deviceId, cmdLog.getId(), e);
            }
        } else {
            log.warn("mqtt gateway not available, command only logged, deviceId={}, logId={}",
                    deviceId, cmdLog.getId());
        }
        return cmdLog.getId();
    }
}
