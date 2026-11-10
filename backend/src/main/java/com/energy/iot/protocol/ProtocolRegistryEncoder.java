package com.energy.iot.protocol;

import com.energy.device.dto.CommandFrame;
import com.energy.device.service.CommandEncoder;
import org.springframework.stereotype.Component;

/**
 * 协议编码适配器（依赖反转：iot 域实现 device 域 {@link CommandEncoder} SPI）。
 *
 * <p>DeviceCommandService 只依赖 device 域的 {@link CommandEncoder} 接口，
 * 本适配器把命令帧路由到 {@link ProtocolRegistry} 中按协议注册的
 * {@link ProtocolCodec#encode}，协议内核实现细节留在 iot 域。</p>
 */
@Component
public class ProtocolRegistryEncoder implements CommandEncoder {

    private final ProtocolRegistry protocolRegistry;

    public ProtocolRegistryEncoder(ProtocolRegistry protocolRegistry) {
        this.protocolRegistry = protocolRegistry;
    }

    @Override
    public byte[] encode(String protocol, CommandFrame frame) {
        return protocolRegistry.mustGet(protocol).encode(frame);
    }
}
