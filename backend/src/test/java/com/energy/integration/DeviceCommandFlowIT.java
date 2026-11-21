package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.dto.CommandRequest;
import com.energy.device.service.CommandTransmitter;
import com.energy.device.service.DeviceCommandService;
import com.energy.iot.protocol.ModbusRtuCodec;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * M2 补强回归 + 批次 B：下行命令经 ProtocolRegistry 按设备协议编码，
 * 编码失败不留悬挂日志，离线设备拒绝下发。
 *
 * <p>发送端用 Mockito 测试替身（{@link MockBean}）：合法请求的编码字节可被捕获断言，
 * 非法请求可断言发送端零交互——即使执行环境有 broker 也不产生真实下行（隔离不依赖
 * 「本机没 broker」）。Modbus 下行回归要求产品预置 scale=0 holding 明确映射；
 * 无映射/缺参/超界请求必须在编码层 400 拒绝，不留日志、不发帧。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeviceCommandFlowIT extends AbstractIT {

    @Autowired
    private DeviceCommandService commandService;

    @Autowired
    private ModbusRtuCodec modbusCodec;

    @Autowired
    private com.energy.device.thingmodel.RegisterMapCache registerMapCache;

    @MockitoBean
    private CommandTransmitter commandTransmitter;

    /** 黄金帧：从站1、0x06、PDU 0x0002（40003 换算）、值 1234、CRC 低字节在前 */
    private static final byte[] GOLDEN_40003_V1234 = {
            0x01, 0x06, 0x00, 0x02, 0x04, (byte) 0xD2, (byte) 0xAA, (byte) 0x97};

    /**
     * MQTT 设备下发：编码 → 交给发送替身；发送成功即落 pending 日志等待 ACK
     * （决策门 E 之前不写 success/failed）；离线拒绝不留日志；非法参数 JSON 编码前拒绝不留日志。
     */
    @Test
    void mqttCommandEncodesAndHandsToTransmitter() {
        Long deviceId = anyDeviceId("mqtt");
        String sn = jdbcTemplate.queryForObject(
                "SELECT sn FROM device_instance WHERE id = ?", String.class, deviceId);
        String originalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM device_instance WHERE id = ?", String.class, deviceId);
        try {
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id = ?", deviceId);

            CommandRequest req = new CommandRequest();
            req.setFunctionCode("setChargePower");
            req.setParams("{\"power\":100}");
            Long logId = commandService.sendCommand(deviceId, req);
            assertNotNull(logId);
            ArgumentCaptor<byte[]> payload = ArgumentCaptor.forClass(byte[].class);
            verify(commandTransmitter).sendEncoded(eq(sn), payload.capture());
            assertTrue(payload.getValue().length > 0, "MQTT 编码产物应非空");
            assertEquals("pending", jdbcTemplate.queryForObject(
                    "SELECT result FROM device_command_log WHERE id = ?", String.class, logId),
                    "发送成功在 ACK 闭环（决策门 E）落地前保持 pending");

            // 离线设备拒绝（编码前拦截，不留日志）
            jdbcTemplate.update("UPDATE device_instance SET status='offline' WHERE id = ?", deviceId);
            Integer before = logCount(deviceId);
            assertThrows(BusinessException.class, () -> commandService.sendCommand(deviceId, req));
            assertEquals(before, logCount(deviceId), "离线拒绝不得留下命令日志");

            // 非法参数 JSON：编码前拒绝，不留日志
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id = ?", deviceId);
            CommandRequest bad = new CommandRequest();
            bad.setFunctionCode("setChargePower");
            bad.setParams("not-a-json");
            assertThrows(BusinessException.class, () -> commandService.sendCommand(deviceId, bad));
            assertEquals(before, logCount(deviceId), "非法参数不得留下命令日志");
        } finally {
            jdbcTemplate.update("UPDATE device_instance SET status = ? WHERE id = ?", originalStatus, deviceId);
        }
    }

    /**
     * Modbus 合法下行：预置 scale=0 holding 映射后，编码产出独立黄金帧
     * （字节序列不经 codec 自身 validate 自证），并交给发送替身。
     */
    @Test
    void modbusLegalCommandProducesGoldenFrame() {
        Long deviceId = anyDeviceId("modbus");
        String sn = jdbcTemplate.queryForObject(
                "SELECT sn FROM device_instance WHERE id = ?", String.class, deviceId);
        Long productId = jdbcTemplate.queryForObject(
                "SELECT product_id FROM device_instance WHERE id = ?", Long.class, deviceId);
        String originalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM device_instance WHERE id = ?", String.class, deviceId);
        seedScale0HoldingMapping(productId);
        try {
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id = ?", deviceId);
            CommandRequest req = new CommandRequest();
            req.setFunctionCode("setChargePower");
            req.setParams("{\"power\":1234}");
            Long logId = commandService.sendCommand(deviceId, req);
            assertNotNull(logId, "Modbus 设备命令应编码成功并落日志");

            ArgumentCaptor<byte[]> payload = ArgumentCaptor.forClass(byte[].class);
            verify(commandTransmitter).sendEncoded(eq(sn), payload.capture());
            assertArrayEquals(GOLDEN_40003_V1234, payload.getValue(),
                    "合法 scale0 holding 映射应编码为独立黄金帧（含 CRC）");
        } finally {
            jdbcTemplate.update("UPDATE device_instance SET status = ? WHERE id = ?", originalStatus, deviceId);
            removeScale0HoldingMapping(productId);
        }
    }

    /**
     * Modbus 非法下行：无功能映射（restart+{}）、有映射但缺参、值越界——全部编码前
     * 400 拒绝：不留命令日志、发送端零交互。
     */
    @Test
    void modbusIllegalCommandsRejectedBeforeFraming() {
        Long deviceId = anyDeviceId("modbus");
        Long productId = jdbcTemplate.queryForObject(
                "SELECT product_id FROM device_instance WHERE id = ?", Long.class, deviceId);
        String originalStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM device_instance WHERE id = ?", String.class, deviceId);
        seedScale0HoldingMapping(productId);
        try {
            jdbcTemplate.update("UPDATE device_instance SET status='online' WHERE id = ?", deviceId);
            Integer before = logCount(deviceId);

            // 无功能映射（审计样例 restart+{}：曾错误回落占位寄存器写 0）
            assertThrows(BusinessException.class, () -> commandService.sendCommand(
                    deviceId, commandRequest("restart", "{}")));
            // 有映射但缺 value/power（漏参不再补 0）
            assertThrows(BusinessException.class, () -> commandService.sendCommand(
                    deviceId, commandRequest("setChargePower", "{}")));
            // 值越 16 位上界
            assertThrows(BusinessException.class, () -> commandService.sendCommand(
                    deviceId, commandRequest("setChargePower", "{\"value\":70000}")));

            assertEquals(before, logCount(deviceId), "被拒绝的下发不得留下命令日志");
            verifyNoInteractions(commandTransmitter);
        } finally {
            jdbcTemplate.update("UPDATE device_instance SET status = ? WHERE id = ?", originalStatus, deviceId);
            removeScale0HoldingMapping(productId);
        }
    }

    /** 编码产物 CRC 自洽（黄金帧已在上一用例独立验证字节，此处复用 codec validate 冒烟） */
    @Test
    void encodedFramePassesOwnValidate() {
        Long productId = jdbcTemplate.queryForObject(
                "SELECT product_id FROM device_instance WHERE protocol = 'modbus' AND deleted = 0 "
                        + "ORDER BY id LIMIT 1",
                Long.class);
        seedScale0HoldingMapping(productId);
        try {
            byte[] frame = modbusCodec.encode(new com.energy.device.dto.CommandFrame(
                    "SN-X", "setChargePower", java.util.Map.of("power", 500), null, productId));
            assertEquals(8, frame.length, "0x06 写单寄存器帧 8 字节");
            assertTrue(modbusCodec.validate(frame), "encode 输出应通过 CRC 校验");
        } finally {
            removeScale0HoldingMapping(productId);
        }
    }

    /**
     * 预置测试专用产品的 setChargePower 明确映射：scale=0 holding、40003（PDU 0x0002）。
     * 插入后 evict 寄存器映射缓存（5 分钟 TTL 会挡住新行）。
     */
    private void seedScale0HoldingMapping(Long productId) {
        jdbcTemplate.update(
                "DELETE FROM thing_register_map WHERE product_id = ? AND metric = 'setChargePower'",
                productId);
        jdbcTemplate.update(
                "INSERT INTO thing_register_map (tenant_id, product_id, metric, register_addr, register_type, scale) "
                        + "VALUES (1, ?, 'setChargePower', 40003, 'holding', 0)",
                productId);
        registerMapCache.evict(productId);
    }

    private void removeScale0HoldingMapping(Long productId) {
        jdbcTemplate.update(
                "DELETE FROM thing_register_map WHERE product_id = ? AND metric = 'setChargePower'",
                productId);
        registerMapCache.evict(productId);
    }

    private static CommandRequest commandRequest(String functionCode, String paramsJson) {
        CommandRequest req = new CommandRequest();
        req.setFunctionCode(functionCode);
        req.setParams(paramsJson);
        return req;
    }

    private Long anyDeviceId(String protocol) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM device_instance WHERE deleted = 0 AND protocol = ? ORDER BY id LIMIT 1",
                Long.class, protocol);
    }

    private Integer logCount(Long deviceId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_command_log WHERE device_id = ?", Integer.class, deviceId);
    }
}
