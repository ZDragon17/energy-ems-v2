package com.energy.device.service;

/**
 * 命令传输 SPI（依赖反转，消解 device→iot 环）。
 *
 * <p>device 域下发命令只依赖本接口（投递已编码的协议报文），传输实现
 * （MQTT 出站网关等）在 iot 域提供。mqtt 未启用时不装配实现，
 * 注入方以 {@code @Autowired(required=false)} 接收 null 并走「仅记录」分支。</p>
 */
public interface CommandTransmitter {

    /**
     * 投递已编码的命令报文到目标设备。
     *
     * @param sn      设备序列号
     * @param payload 协议报文（MQTT JSON 或 Modbus 二进制帧）
     */
    void sendEncoded(String sn, byte[] payload);
}
