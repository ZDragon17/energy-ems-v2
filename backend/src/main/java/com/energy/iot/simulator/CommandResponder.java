package com.energy.iot.simulator;

import com.energy.device.dto.CommandAck;

/**
 * 模拟设备命令应答器（W3 预留接口）。
 *
 * <p>职责：消费 {@code energy/{sn}/command} 的一条命令 payload，产出回发
 * {@code energy/{sn}/command/ack} 的 {@link CommandAck}。真设备协议对接时
 * （如 Modbus 写寄存器成功后按协议回帧）替换实现即可，订阅/发布/凭据 plumbing 不变。</p>
 */
public interface CommandResponder {

    /**
     * 处理一条命令 payload。
     *
     * @param payload 命令原始字节（与平台 CommandEncoder 输出一致）
     * @return 应答回执；null=无法识别，不回 ack（对端按超时扫描终态）
     */
    CommandAck handle(byte[] payload);
}
