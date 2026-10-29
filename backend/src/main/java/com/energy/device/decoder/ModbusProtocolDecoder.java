package com.energy.device.decoder;

import com.energy.common.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * Modbus RTU/TCP 报文解码器（占位实现）。
 *
 * <p>真实工程应按设备寄存器映射表将字节流拆成多帧；此处仅按寄存器地址 → metric 名称做最小映射，
 * 后续按厂商协议扩展。</p>
 */
@Component
public class ModbusProtocolDecoder implements ProtocolDecoder {

    /** 寄存器地址 → 指标名（占位映射） */
    private static final Map<Integer, String> REGISTER_METRIC = Map.of(
            40001, "activePower",
            40003, "soc",
            40005, "temperature"
    );

    @Override
    public String protocolCode() {
        return "modbus";
    }

    @Override
    public TelemetryFrame decode(byte[] payload) {
        // 占位：假定前 2 字节为寄存器地址，随后 4 字节为大端 int32 值
        if (payload.length < 6) {
            throw new BusinessException("Modbus 报文长度不足");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int register = buf.getShort() & 0xFFFF;
        int raw = buf.getInt(2);
        String metric = REGISTER_METRIC.getOrDefault(register, "register_" + register);
        // TODO: 按厂家缩放系数换算
        BigDecimal value = BigDecimal.valueOf(raw).movePointLeft(2);
        // 占位：sn 由上报方在分发层补全；此处返回空 sn，由调用方覆盖
        return new TelemetryFrame("", metric, value, LocalDateTime.now());
    }
}
