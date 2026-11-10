package com.energy.iot.mqtt;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * MQTT 出站网关：向设备发布下行命令。
 *
 * <p>发布 topic：{@code energy/{sn}/command}；payload JSON：
 * {@code {functionCode, params, ts}}。</p>
 *
 * <p>如果 EMQX 未连接或发布失败，仅打 error 日志，不抛异常，不影响主业务流程。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "mqtt.enabled", havingValue = "true", matchIfMissing = false)
public class MqttOutboundGateway {

    private final MessageChannel mqttOutboundChannel;
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入出站通道与 ObjectMapper。
     *
     * @param mqttOutboundChannel 由 {@code MqttConfig} 声明的出站通道
     * @param objectMapper         Jackson 序列化器
     */
    public MqttOutboundGateway(@Qualifier("mqttOutboundChannel") MessageChannel mqttOutboundChannel,
                               ObjectMapper objectMapper) {
        this.mqttOutboundChannel = mqttOutboundChannel;
        this.objectMapper = objectMapper;
    }

    /**
     * 向指定设备下发命令。
     *
     * @param sn           设备序列号
     * @param functionCode 功能码
     * @param params       参数 JSON 字符串
     */
    public void sendCommand(String sn, String functionCode, String params) {
        if (sn == null || sn.isBlank()) {
            log.warn("mqtt sendCommand skip: sn is blank");
            return;
        }
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("functionCode", functionCode);
            payload.put("params", params);
            payload.put("ts", System.currentTimeMillis());
            String json = objectMapper.writeValueAsString(payload);
            sendEncoded(sn, json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            log.error("mqtt sendCommand failed, sn={}, functionCode={}", sn, functionCode, e);
        }
    }

    /**
     * 发布已由 {@code ProtocolCodec#encode} 编码的命令报文（M2.1 下行链路：
     * 命令语义经协议层编码，传输层只负责投递，不再感知协议细节）。
     *
     * <p>发布失败记 error 日志后原样抛出：调用方（命令/OTA）需要据此刻画
     * 指令状态为 failed，静默吞掉会让调用侧永远等待设备回执。</p>
     *
     * @param sn      设备序列号
     * @param payload 协议报文（MQTT JSON 或 Modbus 二进制帧）
     */
    public void sendEncoded(String sn, byte[] payload) {
        if (sn == null || sn.isBlank()) {
            log.warn("mqtt sendEncoded skip: sn is blank");
            return;
        }
        String topic = "energy/" + sn + "/command";
        try {
            mqttOutboundChannel.send(MessageBuilder.withPayload(payload)
                    .setHeader(MqttHeaders.TOPIC, topic)
                    .build());
            log.info("mqtt command published: topic={}, bytes={}", topic, payload.length);
        } catch (Exception e) {
            log.error("mqtt sendEncoded failed, sn={}", sn, e);
            throw new IllegalStateException("MQTT 命令发布失败: " + sn, e);
        }
    }
}
