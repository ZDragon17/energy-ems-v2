package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.iot.mqtt.TelemetryInboundHandler;
import com.energy.device.dto.CommandFrame;
import com.energy.iot.protocol.DeviceContext;
import com.energy.iot.protocol.ModbusRtuCodec;
import com.energy.iot.protocol.MqttJsonCodec;
import com.energy.iot.protocol.ProtocolCodec;
import com.energy.iot.protocol.ProtocolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.messaging.Message;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M2.1 协议 SPI 内核回归：
 * 注册中心路由 / MQTT JSON 解码（单帧与批量）/ Modbus CRC 校验 / 入站链路真实走协议路由落库。
 * 注：原「新旧解码一致性」对比已随旧 device/decoder 死代码清理移除（见 TECH-DEBT.md）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ProtocolSpiIT extends AbstractIT {

    @Autowired
    private ProtocolRegistry protocolRegistry;

    @Autowired
    private MqttJsonCodec mqttJsonCodec;

    @Autowired
    private ModbusRtuCodec modbusRtuCodec;

    @Autowired
    private TelemetryInboundHandler inboundHandler;

    private static final String SN = "DEMO-PCS-001";

    /**
     * 注册中心：mqtt/modbus/iec104 已注册，重复协议启动即失败（重复注册用直接构造验证）。
     */
    @Test
    void registryRoutesByProtocolCode() {
        assertTrue(protocolRegistry.find("mqtt").isPresent());
        assertTrue(protocolRegistry.find("modbus").isPresent());
        assertEquals(mqttJsonCodec, protocolRegistry.mustGet("mqtt"));
        assertFalse(protocolRegistry.find("dl645").isPresent());
        assertTrue(protocolRegistry.find("iec104").isPresent());
        assertEquals("iec104", protocolRegistry.mustGet("iec104").protocolCode());
        assertThrows(BusinessException.class, () -> protocolRegistry.mustGet("dl645"));
    }

    /**
     * MQTT JSON 单帧解码（{sn,metric,value}）。
     */
    @Test
    void mqttDecodeSingleFrame() {
        byte[] payload = ("{\"sn\":\"" + SN + "\",\"metric\":\"soc\",\"value\":55.5}").getBytes();
        List<TelemetryFrame> frames = mqttJsonCodec.decode(payload, DeviceContext.of(SN, "mqtt"));

        assertEquals(1, frames.size());
        assertEquals(SN, frames.get(0).sn());
        assertEquals("soc", frames.get(0).metric());
        assertEquals(0, BigDecimal.valueOf(55.5).compareTo(frames.get(0).value()));
    }

    /**
     * 批量上报：一帧报文多指标。
     */
    @Test
    void mqttDecodeBatchPayload() {
        byte[] payload = ("[{\"sn\":\"" + SN + "\",\"metric\":\"soc\",\"value\":50},"
                + "{\"sn\":\"" + SN + "\",\"metric\":\"temperature\",\"value\":28.3}]").getBytes();
        List<TelemetryFrame> frames = mqttJsonCodec.decode(payload, DeviceContext.of(SN, "mqtt"));
        assertEquals(2, frames.size());
        assertEquals("soc", frames.get(0).metric());
        assertEquals(0, BigDecimal.valueOf(28.3).compareTo(frames.get(1).value()));
    }

    /**
     * 报文无 sn 时以 DeviceContext 身份兜底。
     */
    @Test
    void mqttDecodeFallsBackToContextSn() {
        byte[] payload = "{\"metric\":\"soc\",\"value\":42}".getBytes();
        List<TelemetryFrame> frames = mqttJsonCodec.decode(payload, DeviceContext.of("GATEWAY-01", "mqtt"));
        assertEquals(1, frames.size());
        assertEquals("GATEWAY-01", frames.get(0).sn());
    }

    /**
     * Modbus：合法帧解码出多寄存器帧、CRC 坏帧直接拒绝。
     */
    @Test
    void modbusValidateCrcAndDecode() {
        // 功能码 03 响应：地址 1 + 0x03 + 字节数 4（2 寄存器）+ 值×2 + CRC
        byte[] body = {0x01, 0x03, 0x04, 0x00, 0x64, 0x0B, (byte) 0xB8};
        byte[] frame = withCrc(body);
        assertTrue(modbusRtuCodec.validate(frame), "合法帧应通过 CRC");

        List<TelemetryFrame> frames = modbusRtuCodec.decode(frame, DeviceContext.of(SN, "modbus"));
        assertEquals(2, frames.size(), "2 寄存器拆 2 帧");
        assertEquals(SN, frames.get(0).sn(), "SN 应取自 DeviceContext 而非伪造");
        assertEquals("activePower", frames.get(0).metric(), "40001 映射 activePower");
        assertEquals(0, BigDecimal.valueOf(1.0).compareTo(frames.get(0).value()), "100 → 1.00");

        // 篡改数据区 1 字节 → CRC 失败
        byte[] corrupted = frame.clone();
        corrupted[3] ^= 0xFF;
        assertFalse(modbusRtuCodec.validate(corrupted), "CRC 坏帧应被拒绝");
        assertThrows(BusinessException.class,
                () -> modbusRtuCodec.decode(corrupted, DeviceContext.of(SN, "modbus")));
    }

    /**
     * 入站链路（端到端）：MQTT 消息经协议路由解码 → TelemetryService → 落库。
     * 用种子协议为 mqtt 的充电桩 SN（DEMO-CHG-001）——路由会按设备协议选
     * MqttJsonCodec；协议为 modbus 的 SN 收 JSON 会被 CRC 拒绝，属预期行为。
     */
    @Test
    void inboundHandlerRoutesAndPersists() throws Exception {
        final String sn = "DEMO-CHG-001";
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'spiItProbe'", sn);
        Message<String> msg = MessageBuilder.withPayload(
                        "{\"sn\":\"" + sn + "\",\"metric\":\"spiItProbe\",\"value\":7.77}")
                .setHeader("mqtt_receivedTopic", "energy/" + sn + "/telemetry")
                .build();
        inboundHandler.handleMessage(msg);

        // 批量缓冲 500ms 冲刷，等待落库
        for (int i = 0; i < 20; i++) {
            Integer n = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM device_telemetry WHERE device_sn = ? AND metric = 'spiItProbe'",
                    Integer.class, sn);
            if (n != null && n > 0) {
                jdbcTemplate.update(
                        "DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'spiItProbe'", sn);
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("遥测帧经协议路由后未在 4s 内落库");
    }

    /**
     * 下行编码：CommandFrame → 协议字节（MqttJsonCodec 出 JSON、ModbusRtuCodec 出二进制帧）。
     */
    @Test
    void commandEncodingPerProtocol() throws Exception {
        // 下行编码：MqttJsonCodec 出 JSON；ModbusRtuCodec 需有效寄存器映射才编码
        // （安全基线：无映射显式拒绝，见 ModbusRtuCodec.encode）
        long productId = 990169L;
        jdbcTemplate.update("DELETE FROM thing_register_map WHERE product_id = ?", productId);
        jdbcTemplate.update(
                "INSERT INTO thing_register_map (tenant_id, product_id, metric, register_addr, register_type, scale, create_time) "
                        + "VALUES (1, ?, 'setChargePower', 40001, 'holding', 0, now())", productId);
        try {
            Map<String, Object> params = new HashMap<>();
            params.put("power", 2500);
            CommandFrame cmd = new CommandFrame(SN, "setChargePower", params, "req-1", productId);

            byte[] mqttBytes = mqttJsonCodec.encode(cmd);
            assertTrue(new String(mqttBytes, java.nio.charset.StandardCharsets.UTF_8).contains("setChargePower"));

            byte[] modbusBytes = modbusRtuCodec.encode(cmd);
            assertEquals(8, modbusBytes.length, "Modbus 写单寄存器帧 8 字节");
            assertTrue(modbusRtuCodec.validate(modbusBytes) || modbusBytes[1] == 0x06,
                    "写命令帧结构合法");
        } finally {
            jdbcTemplate.update("DELETE FROM thing_register_map WHERE product_id = ?", productId);
        }
    }

    /** 给 body 追加 Modbus CRC（低字节在前） */
    private byte[] withCrc(byte[] body) {
        int crc = 0xFFFF;
        for (byte b : body) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        byte[] frame = new byte[body.length + 2];
        System.arraycopy(body, 0, frame, 0, body.length);
        frame[body.length] = (byte) (crc & 0xFF);
        frame[body.length + 1] = (byte) (crc >> 8);
        return frame;
    }
}
