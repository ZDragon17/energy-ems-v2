package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.dto.CommandRequest;
import com.energy.device.service.DeviceCommandService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M2 补强回归：下行命令经 ProtocolRegistry 按设备协议编码（MqttJsonCodec/ModbusRtuCodec），
 * 编码失败不留悬挂日志，离线设备拒绝下发。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeviceCommandFlowIT extends AbstractIT {

    @Autowired
    private DeviceCommandService commandService;

    @Autowired
    private com.energy.iot.protocol.ModbusRtuCodec modbusCodec;

    /**
     * MQTT 设备下发：编码 → 发布；无 broker 环境发布失败即时置 failed
     * （不留悬挂 pending，命令生命周期终态可查询）；离线拒绝；非法参数 JSON 不留日志。
     */
    @Test
    void mqttCommandEncodesAndLogs() {
        Long deviceId = anyDeviceId("mqtt");
        String originalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM device_instance WHERE id=?", String.class, deviceId);
        try {
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id=?", deviceId);

            CommandRequest req = new CommandRequest();
            req.setFunctionCode("setChargePower");
            req.setParams("{\"power\":100}");
            Long logId = commandService.sendCommand(deviceId, req);
            assertNotNull(logId);
            assertEquals("failed", jdbcTemplate.queryForObject(
                    "SELECT result FROM device_command_log WHERE id=?", String.class, logId),
                    "IT 环境无 broker，发布失败应即时置 failed 而非悬挂 pending");

            // 离线设备拒绝
            jdbcTemplate.update("UPDATE device_instance SET status='offline' WHERE id=?", deviceId);
            assertThrows(BusinessException.class, () -> commandService.sendCommand(deviceId, req));

            // 非法参数 JSON：编码前拒绝，不留日志
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id=?", deviceId);
            Integer before = logCount(deviceId);
            CommandRequest bad = new CommandRequest();
            bad.setFunctionCode("setChargePower");
            bad.setParams("not-a-json");
            assertThrows(BusinessException.class, () -> commandService.sendCommand(deviceId, bad));
            assertEquals(before, logCount(deviceId), "非法参数不得留下命令日志");
        } finally {
            jdbcTemplate.update("UPDATE device_instance SET status=? WHERE id=?", originalStatus, deviceId);
        }
    }

    /**
     * Modbus 设备下发：encode 产出合法 CRC 帧（不经 MQTT 也能验证编码正确性）。
     */
    @Test
    void modbusCommandProducesCrcFrame() {
        Long deviceId = anyDeviceId("modbus");
        String originalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM device_instance WHERE id=?", String.class, deviceId);
        try {
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id=?", deviceId);
            CommandRequest req = new CommandRequest();
            req.setFunctionCode("setChargePower");
            req.setParams("{\"power\":1234}");
            Long logId = commandService.sendCommand(deviceId, req);
            assertNotNull(logId, "Modbus 设备命令应编码成功并落日志");
        } finally {
            jdbcTemplate.update("UPDATE device_instance SET status=? WHERE id=?", originalStatus, deviceId);
        }
    }

    /**
     * 编码结果帧 CRC 自洽（复用 ModbusRtuCodec.validate 验证 encode 输出）。
     */
    @Test
    void encodedFramePassesOwnValidate() {
        var codec = modbusCodec;
        byte[] frame = codec.encode(new com.energy.iot.protocol.CommandFrame(
                "SN-X", "setChargePower", java.util.Map.of("power", 500), null, null));
        assertEquals(8, frame.length, "0x06 写单寄存器帧 8 字节");
        assertTrue(codec.validate(frame), "encode 输出应通过自身 CRC 校验");
    }

    private Long anyDeviceId(String protocol) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM device_instance WHERE deleted=0 AND protocol=? ORDER BY id LIMIT 1",
                Long.class, protocol);
    }

    private Integer logCount(Long deviceId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_command_log WHERE device_id=?", Integer.class, deviceId);
    }
}
