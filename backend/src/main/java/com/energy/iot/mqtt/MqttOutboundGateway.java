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
            String topic = "energy/" + sn + "/command";
            mqttOutboundChannel.send(MessageBuilder.withPayload(json)
                    .setHeader(MqttHeaders.TOPIC, topic)
                    .build());
            log.info("mqtt command published: topic={}, payload={}", topic, json);
        } catch (Exception e) {
            log.error("mqtt sendCommand failed, sn={}, functionCode={}", sn, functionCode, e);
        }
    }
}
