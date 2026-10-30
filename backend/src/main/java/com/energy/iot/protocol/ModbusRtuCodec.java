package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Modbus RTU 编解码器（M2.1）：标准帧 [地址(1B)][功能码(1B)][数据(NB)][CRC(2B低在前)]。
 *
 * <p>相对旧 ModbusProtocolDecoder 的修正：CRC 校验前置（校验失败丢弃，
 * 不做任何业务处理）；多寄存器响应帧拆多帧遥测；SN 由 DeviceContext 提供，
 * 不再伪造空 sn。寄存器映射仍为占位（同旧实现），真实厂商映射表后续按
 * product_template.thing_model_json 接入。</p>
 */
@Component
public class ModbusRtuCodec implements ProtocolCodec {

    /** 寄存器地址 → 指标名（占位映射，后续接物模型） */
    private static final Map<Integer, String> REGISTER_METRIC = Map.of(
            40001, "activePower",
            40003, "soc",
            40005, "temperature"
    );

    /** 缩放系数（协议值 × 10^-2 = 业务值，占位同旧实现） */
    private static final int SCALE = 2;

    @Override
    public String protocolCode() {
        return "modbus";
    }

    @Override
    public boolean validate(byte[] payload) {
        // 最小帧：地址+功能码+CRC = 5B；CRC 尾 2 字节低在前
        return payload != null && payload.length >= 5 && checkCrc(payload);
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        if (!validate(payload)) {
            throw new BusinessException("Modbus CRC 校验失败");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int slave = buf.get() & 0xFF;
        int function = buf.get() & 0xFF;
        // 功能码 0x03 读保持寄存器响应：[字节数(1B)][寄存器值...（大端 2B/个）]
        if (function != 0x03) {
            throw new BusinessException("不支持的 Modbus 功能码: 0x" + Integer.toHexString(function));
        }
        int byteCount = buf.get() & 0xFF;
        int registerCount = byteCount / 2;
        if (payload.length < 3 + byteCount + 2) {
            throw new BusinessException("Modbus 帧声明长度与实际载荷不一致");
        }
        // 从站地址映射占位：地址 1 → ctx.sn（单设备一帧的场景）；多从站网关后续扩展
        String sn = ctx.sn() != null && !ctx.sn().isEmpty() ? ctx.sn() : "modbus-" + slave;
        List<TelemetryFrame> frames = new ArrayList<>(registerCount);
        for (int i = 0; i < registerCount; i++) {
            int register = 40001 + i * 2;
            String metric = REGISTER_METRIC.getOrDefault(register, "register_" + register);
            int raw = buf.getShort() & 0xFFFF;
            frames.add(new TelemetryFrame(sn, metric,
                    BigDecimal.valueOf(raw).movePointLeft(SCALE), LocalDateTime.now()));
        }
        return frames;
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        // 占位：写单寄存器 0x06 帧 [地址][0x06][寄存器高][寄存器低][值高][值低][CRC]
        Object power = cmd.params() == null ? null : cmd.params().get("power");
        int value = power == null ? 0 : Integer.parseInt(String.valueOf(power));
        byte[] body = new byte[6];
        body[0] = 1;
        body[1] = 0x06;
        body[2] = (byte) 0x4C; // 寄存器 0x4C38 = 19512（占位映射 40001）
        body[3] = 0x38;
        body[4] = (byte) (value >> 8);
        body[5] = (byte) value;
        byte[] frame = new byte[8];
        System.arraycopy(body, 0, frame, 0, 6);
        int crc = crc16(body);
        frame[6] = (byte) (crc & 0xFF);
        frame[7] = (byte) (crc >> 8);
        return frame;
    }

    /**
     * Modbus CRC-16（多项式 0xA001 初值 0xFFFF）。
     */
    private int crc16(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        return crc & 0xFFFF;
    }

    private boolean checkCrc(byte[] payload) {
        int len = payload.length;
        byte[] body = new byte[len - 2];
        System.arraycopy(payload, 0, body, 0, len - 2);
        int expected = crc16(body);
        int actual = (payload[len - 2] & 0xFF) | ((payload[len - 1] & 0xFF) << 8);
        return expected == actual;
    }
}
