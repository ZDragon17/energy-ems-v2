package com.energy.device.decoder;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * MQTT JSON 报文解码器。约定报文：{sn, metric, value, ts?}。
 */
@Component
public class MqttProtocolDecoder implements ProtocolDecoder {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String protocolCode() {
        return "mqtt";
    }

    @Override
    public TelemetryFrame decode(byte[] payload) {
        try {
            JsonNode node = objectMapper.readTree(payload);
            String sn = node.path("sn").asText();
            String metric = node.path("metric").asText();
            BigDecimal value = BigDecimal.valueOf(node.path("value").asDouble());
            LocalDateTime ts = node.has("ts")
                    ? LocalDateTime.parse(node.path("ts").asText())
                    : LocalDateTime.now();
            if (sn.isEmpty() || metric.isEmpty()) {
                throw new BusinessException("MQTT 报文缺少 sn/metric");
            }
            return new TelemetryFrame(sn, metric, value, ts);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("MQTT 报文解析失败: " + e.getMessage());
        }
    }
}
