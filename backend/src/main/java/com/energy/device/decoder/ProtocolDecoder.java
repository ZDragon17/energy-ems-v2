package com.energy.device.decoder;

/**
 * 协议解码器 SPI：新增协议只需实现本接口并标注 {@code @Component}，
 * 分发器会按 {@link #protocolCode()} 自动路由。
 */
public interface ProtocolDecoder {

    /**
     * 协议编码，与 device_instance.protocol 字段对齐。
     *
     * @return mqtt / modbus / ...
     */
    String protocolCode();

    /**
     * 将原始报文解码为一帧遥测。
     *
     * @param payload 原始字节
     * @return 解码结果
     */
    TelemetryFrame decode(byte[] payload);
}
