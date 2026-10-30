package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Modbus RTU 编解码器（M2.1/M2.2）：标准帧 [地址(1B)][功能码(1B)][数据(NB)][CRC(2B低在前)]。
 *
 * <p>相对旧 ModbusProtocolDecoder 的修正：CRC 校验前置（校验失败丢弃，
 * 不做任何业务处理）；多寄存器响应帧拆多帧遥测；SN 由 DeviceContext 提供，
 * 不再伪造空 sn。寄存器映射（M2.2）：有产品物模型寄存器映射（thing_register_map）
 * 时按映射取指标名与缩放，无映射回落内置占位表（老设备零影响）。</p>
 */
@Component
@RequiredArgsConstructor
public class ModbusRtuCodec implements ProtocolCodec {

    /** 无物模型映射时的寄存器地址 → 指标名（占位映射，帧起点固定 40001） */
    private static final Map<Integer, String> REGISTER_METRIC = Map.of(
            40001, "activePower",
            40003, "soc",
            40005, "temperature"
    );

    /** 占位映射的缩放系数（协议值 × 10^-2 = 业务值） */
    private static final int DEFAULT_SCALE = 2;

    /** 每指标占用的寄存器数（2 寄存器 = 32 位值） */
    private static final int REGISTERS_PER_METRIC = 2;

    private final com.energy.device.thingmodel.RegisterMapCache registerMapCache;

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
        List<com.energy.device.thingmodel.RegisterMapCache.RegisterDef> defs =
                registerMapCache.byProduct(ctx.productId());
        // 有映射时帧起点 = 最小映射地址（网关按块读取），否则固定 40001
        int baseAddr = defs.isEmpty() ? 40001
                : defs.stream().mapToInt(com.energy.device.thingmodel.RegisterMapCache.RegisterDef::registerAddr)
                        .min().orElse(40001);
        Map<Integer, com.energy.device.thingmodel.RegisterMapCache.RegisterDef> byAddr = defs.stream()
                .collect(java.util.stream.Collectors.toMap(
                        com.energy.device.thingmodel.RegisterMapCache.RegisterDef::registerAddr, d -> d));
        List<TelemetryFrame> frames = new ArrayList<>(registerCount);
        for (int i = 0; i < registerCount; i++) {
            int register = baseAddr + i * REGISTERS_PER_METRIC;
            var def = byAddr.get(register);
            String metric = def == null ? REGISTER_METRIC.getOrDefault(register, "register_" + register)
                    : def.metric();
            int scale = def == null ? DEFAULT_SCALE : def.scale();
            int raw = buf.getShort() & 0xFFFF;
            frames.add(new TelemetryFrame(sn, metric,
                    BigDecimal.valueOf(raw).movePointLeft(scale), LocalDateTime.now()));
        }
        return frames;
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        // 写单寄存器 0x06 帧 [地址][0x06][寄存器高][寄存器低][值高][值低][CRC]
        // 有物模型映射时按 functionCode（即指标名）取映射地址，否则回落占位 40001
        var defs = registerMapCache.byProduct(cmd.productId());
        var def = defs.stream()
                .filter(d -> d.metric().equals(cmd.functionCode()))
                .findFirst().orElse(null);
        int addr = def != null ? def.registerAddr() : 40001;
        Object raw = cmd.params() == null ? null
                : (cmd.params().containsKey("value") ? cmd.params().get("value") : cmd.params().get("power"));
        int value = raw == null ? 0 : Integer.parseInt(String.valueOf(raw));
        byte[] body = new byte[6];
        body[0] = 1;
        body[1] = 0x06;
        body[2] = (byte) (addr >> 8);
        body[3] = (byte) (addr & 0xFF);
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
