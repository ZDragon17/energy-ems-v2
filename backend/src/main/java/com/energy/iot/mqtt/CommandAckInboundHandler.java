package com.energy.iot.mqtt;

import com.energy.device.dto.CommandAck;
import com.energy.device.service.DeviceCommandService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessagingException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * MQTT 命令回执入站处理器（G2-A 闭环，仅 MQTT JSON 设备）。
 *
 * <p>订阅 {@code energy/+/command/ack}（独立 Paho 客户端，见 MqttConfig
 * {@code mqttAckInbound}）：topic SN 段与 payload 解出 {@link CommandAck} 后交
 * device 域 {@link DeviceCommandService#processCommandAck} 完成字段契约校验、
 * requestId 定位与条件终态更新。平台对设备回执不持有发布侧连接身份，设备级
 * ACL（只能发布自身 SN 的 telemetry/command/ack）由 broker 授权回调收口
 * （EmqxAuthService）。</p>
 *
 * <p>任何异常都只记日志，不向外抛，避免影响 MQTT 容器线程（同 TelemetryInboundHandler）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommandAckInboundHandler implements MessageHandler {

    private final DeviceCommandService deviceCommandService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 处理一条命令回执。
     *
     * @param message Spring Integration 消息，payload 为 JSON 字节，topic 头 energy/{sn}/command/ack
     * @throws MessagingException 不会向外抛出，所有异常已被捕获
     */
    @Override
    public void handleMessage(Message<?> message) throws MessagingException {
        String topic = message.getHeaders().get(MqttHeaders.RECEIVED_TOPIC, String.class);
        byte[] bytes = toBytes(message.getPayload());
        if (topic == null || bytes == null) {
            log.warn("command ack inbound: null topic or payload, ignore");
            return;
        }
        String topicSn = snFromAckTopic(topic);
        if (topicSn.isEmpty()) {
            log.warn("command ack inbound: topic has no sn segment, topic={}", topic);
            return;
        }
        CommandAck ack;
        try {
            ack = objectMapper.readValue(bytes, CommandAck.class);
        } catch (Exception e) {
            // 非法 ACK 只诊断：不是 JSON 或解析失败都不落状态
            log.warn("command ack rejected: payload not parseable JSON, topic={}, bytes={}, reason={}",
                    topic, bytes.length, e.getMessage());
            return;
        }
        try {
            deviceCommandService.processCommandAck(topicSn, ack);
        } catch (Exception e) {
            log.error("command ack processing failed, topic={}, sn={}", topic, topicSn, e);
        }
    }

    /** topic energy/{sn}/command/ack 取 SN 段；段数不足或非 command/ack 尾段返回空串（拒收） */
    private String snFromAckTopic(String topic) {
        String[] parts = topic.split("/");
        return parts.length >= 4 && "command".equals(parts[2]) && "ack".equals(parts[3])
                ? parts[1] : "";
    }

    private byte[] toBytes(Object payload) {
        if (payload instanceof byte[] b) {
            return b;
        }
        if (payload == null) {
            return null;
        }
        return payload.toString().getBytes(StandardCharsets.UTF_8);
    }
}
