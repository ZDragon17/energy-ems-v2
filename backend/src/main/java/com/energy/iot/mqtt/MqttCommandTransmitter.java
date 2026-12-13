package com.energy.iot.mqtt;

import com.energy.device.service.CommandTransmitter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * MQTT 命令传输适配器（依赖反转：iot.mqtt 实现 device 域 {@link CommandTransmitter} SPI）。
 *
 * <p>与 {@link MqttOutboundGateway} 同条件装配（mqtt.enabled=true）；
 * mqtt 未启用时本 Bean 不注册，DeviceCommandService 的
 * {@code @Autowired(required=false)} 注入为 null，命令仅落日志不真实下发。</p>
 */
@Component
@ConditionalOnProperty(name = "mqtt.enabled", havingValue = "true", matchIfMissing = false)
public class MqttCommandTransmitter implements CommandTransmitter {

    private final MqttOutboundGateway gateway;

    public MqttCommandTransmitter(MqttOutboundGateway gateway) {
        this.gateway = gateway;
    }

    @Override
    public void sendEncoded(String sn, byte[] payload) {
        gateway.sendEncoded(sn, payload);
    }
}
