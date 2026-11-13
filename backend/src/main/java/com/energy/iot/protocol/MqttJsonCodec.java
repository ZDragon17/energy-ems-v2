package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MQTT JSON 编解码器（M2.1）：兼容单帧 {sn, metric, value, ts} 与
 * 批量 [{...}, {...}] 两种上报形态，批量形态一次报文多指标，减少上报次数。
 *
 * <p>decode 与旧 MqttProtocolDecoder 语义一致（IT 对比保障），
 * 另补 encode（命令 JSON）与 validate（可解析 JSON 即合法）。
 * 设备身份以传输层（topic）sn 为准：payload 自述 sn 与 topic 不一致时
 * 丢弃该帧并 warn；ts 兼容 epoch 毫秒/秒与带 Z/偏移的 ISO，坏时间戳
 * 降级为服务器时间，不因单帧异常拖垮整批。</p>
 */
@Slf4j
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
                TelemetryFrame frame = toFrame(node, ctx);
                if (frame != null) {
                    frames.add(frame);
                }
            }
            return frames;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(500, "MQTT 报文解析失败: " + e.getMessage());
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
            throw new BusinessException(500, "MQTT 命令编码失败: " + e.getMessage());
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

    /** 身份不一致/无有效内容的帧返回 null（跳过该帧，不拖垮整批） */
    private TelemetryFrame toFrame(Map<String, Object> node, DeviceContext ctx) {
        String topicSn = ctx.sn();
        String payloadSn = str(node.get("sn"));
        // 设备身份以 topic 中的 sn 为准：payload 自述 sn 与 topic 不一致视为伪造/串报
        String sn;
        if (topicSn != null && !topicSn.isEmpty()) {
            if (payloadSn != null && !payloadSn.isEmpty() && !payloadSn.equals(topicSn)) {
                log.warn("mqtt payload sn 与 topic 不一致, 丢弃该帧: topicSn={}, payloadSn={}",
                        topicSn, payloadSn);
                return null;
            }
            sn = topicSn;
        } else {
            // topic 解析不出 SN（网关聚合上报形态）时以 payload 自述兜底
            sn = payloadSn;
        }
        String metric = str(node.get("metric"));
        Object rawValue = node.get("value");
        if (sn == null || sn.isEmpty() || metric == null || metric.isEmpty() || rawValue == null) {
            throw new BusinessException(500, "MQTT 报文缺少 sn/metric/value");
        }
        return new TelemetryFrame(sn, metric, new BigDecimal(String.valueOf(rawValue)), parseTs(node.get("ts")));
    }

    /**
     * ts 解析：兼容 epoch 毫秒/秒（数值型）与 ISO（带 Z/偏移/本地形态），
     * 坏时间戳降级为服务器时间并 warn，不抛异常拖垮整批。
     */
    private LocalDateTime parseTs(Object raw) {
        if (raw == null) {
            return LocalDateTime.now();
        }
        try {
            if (raw instanceof Number n) {
                long epoch = n.longValue();
                // 秒级 10 位 vs 毫秒级 13 位：以 10^11 为分界（覆盖到 5138 年的秒级时间戳）
                Instant instant = epoch > 100_000_000_000L
                        ? Instant.ofEpochMilli(epoch) : Instant.ofEpochSecond(epoch);
                return LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
            }
            String s = String.valueOf(raw).trim();
            try {
                return LocalDateTime.ofInstant(Instant.parse(s), ZoneId.systemDefault());
            } catch (Exception ignored) {
                // 非 Instant 形态（无 Z/无偏移），继续尝试
            }
            try {
                return LocalDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            } catch (Exception ignored) {
                // 无偏移形态，继续尝试
            }
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (Exception e) {
            log.warn("mqtt ts 无法解析, 降级为服务器时间: {}", raw);
            return LocalDateTime.now();
        }
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /** 解析结果统一容器（单帧/批量归一） */
    private record JsonOrArray(List<Map<String, Object>> nodes) {
    }
}
