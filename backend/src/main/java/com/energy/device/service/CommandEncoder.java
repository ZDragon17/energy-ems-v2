package com.energy.device.service;

import com.energy.device.dto.CommandFrame;

/**
 * 命令编码 SPI（依赖反转，消解 device→iot 环）。
 *
 * <p>device 域需要把命令帧编码为协议报文，但不直接依赖协议内核实现
 * （ProtocolRegistry/ProtocolCodec 在 iot 域）；由 iot 域提供本接口实现
 * （ProtocolRegistryEncoder 适配 ProtocolRegistry），依赖方向收敛为
 * device ← iot 单向。</p>
 */
public interface CommandEncoder {

    /**
     * 按设备协议编码命令帧为协议报文。
     *
     * @param protocol 协议编码（device_instance.protocol，mqtt/modbus/...）
     * @param frame    命令帧
     * @return 协议报文字节
     */
    byte[] encode(String protocol, CommandFrame frame);
}
