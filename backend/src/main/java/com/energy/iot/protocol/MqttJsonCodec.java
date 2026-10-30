package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MQTT JSON 编解码器（M2.1）：兼容单帧 {sn, metric, value, ts} 与
 * 批量 [{...}, {...}] 两种上报形态，批量形态一次报文多指标，减少上报次数。
 *
 * <p>decode 与旧 MqttProtocolDecoder 语义一致（IT 对比保障），
 * 另补 encode（命令 JSON）与 validate（可解析 JSON 即合法）。</p>
 */
@Component
public class MqttJsonCodec implements ProtocolCodec {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String protocolCode() {
        return "mqtt";
    }

    @Override
    public boolean validate(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return false;
        }
        try {
            objectMapper.readTree(payload);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        try {
            JsonOrArray root = parse(payload);
            List<TelemetryFrame> frames = new ArrayList<>();
            for (Map<String, Object> node : root.nodes()) {
                frames.add(toFrame(node, ctx));
            }
            return frames;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("MQTT 报文解析失败: " + e.getMessage());
        }
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("functionCode", cmd.functionCode());
            payload.put("params", cmd.params());
            payload.put("ts", System.currentTimeMillis());
            if (cmd.requestId() != null) {
                payload.put("requestId", cmd.requestId());
            }
            return objectMapper.writeValueAsBytes(payload);
        } catch (Exception e) {
            throw new BusinessException("MQTT 命令编码失败: " + e.getMessage());
        }
    }

    /** 单对象或数组统一解析为节点列表 */
    private JsonOrArray parse(byte[] payload) throws Exception {
        String head = new String(payload, 0, 1, java.nio.charset.StandardCharsets.UTF_8).trim();
        if ("[".equals(head)) {
            List<Map<String, Object>> list = objectMapper.readValue(payload,
                    new TypeReference<List<Map<String, Object>>>() {
                    });
            return new JsonOrArray(list);
        }
        Map<String, Object> node = objectMapper.readValue(payload,
                new TypeReference<Map<String, Object>>() {
                });
        return new JsonOrArray(List.of(node));
    }

    private TelemetryFrame toFrame(Map<String, Object> node, DeviceContext ctx) {
        String sn = str(node.get("sn"));
        // 报文未带 sn（Modbus 类网关转 JSON 的形态）时以传输层身份为准
        if (sn == null || sn.isEmpty()) {
            sn = ctx.sn();
        }
        String metric = str(node.get("metric"));
        Object rawValue = node.get("value");
        if (sn == null || sn.isEmpty() || metric == null || metric.isEmpty() || rawValue == null) {
            throw new BusinessException("MQTT 报文缺少 sn/metric/value");
        }
        LocalDateTime ts = node.get("ts") == null ? LocalDateTime.now()
                : LocalDateTime.parse(str(node.get("ts")));
        return new TelemetryFrame(sn, metric, new BigDecimal(String.valueOf(rawValue)), ts);
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** 解析结果统一容器（单帧/批量归一） */
    private record JsonOrArray(List<Map<String, Object>> nodes) {
    }
}
