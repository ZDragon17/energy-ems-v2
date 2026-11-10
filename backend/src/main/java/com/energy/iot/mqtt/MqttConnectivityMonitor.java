package com.energy.iot.mqtt;

import com.energy.common.observability.BusinessMetrics;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.integration.mqtt.event.MqttConnectionFailedEvent;
import org.springframework.integration.mqtt.event.MqttSubscribedEvent;
import org.springframework.integration.mqtt.inbound.MqttPahoMessageDrivenChannelAdapter;
import org.springframework.stereotype.Component;

/**
 * MQTT 连接状态观测（M5 可观测）。
 *
 * <p>Spring Integration MQTT adapter 在连接成功（订阅完成）与连接断开/失败时
 * 发布 {@link MqttSubscribedEvent} / {@link MqttConnectionFailedEvent}，
 * 此处监听并驱动 {@code energy.mqtt.connected} Gauge（1=已连接 0=断开）。
 * 事件驱动、零轮询、零侵入。</p>
 *
 * <p>与 MqttConfig 同条件装配（mqtt.enabled=true）：MQTT 有意关闭时不注册该 Gauge，
 * 避免恒为 0 触发「断连」误告警。只认入站订阅适配器的事件——出站 handler 只会发失败事件、
 * 从不发订阅事件，若也计入，出站一次失败就会把 Gauge 永久置 0。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "mqtt.enabled", havingValue = "true")
@RequiredArgsConstructor
public class MqttConnectivityMonitor {

    private final BusinessMetrics metrics;

    @PostConstruct
    void registerGauge() {
        metrics.registerMqttConnectedGauge();
    }

    /** 订阅成功 = broker 连接建立且订阅完成 → 置在线 */
    @EventListener
    public void onSubscribed(MqttSubscribedEvent event) {
        metrics.setMqttConnected(true);
        log.info("MQTT 连接建立（订阅完成）, clientId={}", event.getSource());
    }

    /** 入站连接丢失/失败 → 置离线（自动重连恢复后由 MqttSubscribedEvent 再置在线） */
    @EventListener
    public void onConnectionFailed(MqttConnectionFailedEvent event) {
        if (!(event.getSource() instanceof MqttPahoMessageDrivenChannelAdapter)) {
            log.warn("MQTT 出站连接失败（不影响入站订阅状态）, source={}", event.getSource());
            return;
        }
        metrics.setMqttConnected(false);
        log.warn("MQTT 入站连接断开, clientId={}", event.getSource());
    }
}
