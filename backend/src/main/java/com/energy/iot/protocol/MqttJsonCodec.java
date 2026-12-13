package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.energy.device.thingmodel.ThingPointMapFacade;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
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

    /**
     * 物模型短码门面。Spring 容器注入；单测按无参 new 时不注入，
     * 紧凑帧路径会 fail-closed，普通 JSON 帧行为不受影响。
     */
    private ThingPointMapFacade pointMapFacade;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointMapFacade(ThingPointMapFacade pointMapFacade) {
        this.pointMapFacade = pointMapFacade;
    }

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
            List<Object> nodes = parse(payload);
            if (nodes.stream().anyMatch(List.class::isInstance)) {
                requireCompactContext(ctx);
            }
            List<TelemetryFrame> frames = new ArrayList<>();
            int skipped = 0;
            for (Object node : nodes) {
                try {
                    TelemetryFrame frame = toFrame(node, ctx);
                    if (frame != null) {
                        frames.add(frame);
                    }
                } catch (BusinessException | NumberFormatException e) {
                    // 复审 F-05：单帧畸形（如 value 非数值触发 NumberFormatException）只跳过该帧
                    // 并计数，绝不因一帧异常把整批报文一起丢弃（其余帧仍尽力解码）。
                    skipped++;
                    log.warn("mqtt frame skipped: sn={} cause={}", ctx.sn(), e.getClass().getSimpleName());
                }
            }
            if (skipped > 0) {
                log.warn("mqtt decode skipped {} malformed frame(s): sn={}", skipped, ctx.sn());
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

    /**
     * 单对象、对象数组、紧凑短码数组统一解析为节点列表。
     * 紧凑形态：{@code [["P", 8560, 1764000000000], ["Hz", 50.02]]}——
     * 首元素是物模型 property.code，云端按产品短码表还原 metric。
     */
    private List<Object> parse(byte[] payload) throws Exception {
        JsonNode root = objectMapper.readTree(payload);
        if (root == null || !root.isArray()) {
            return List.of(objectMapper.convertValue(root, new TypeReference<Map<String, Object>>() {
            }));
        }
        List<Object> out = new ArrayList<>(root.size());
        for (JsonNode node : root) {
            if (node.isArray()) {
                List<Object> compact = new ArrayList<>(node.size());
                node.forEach(v -> compact.add(v.isValueNode()
                        ? objectMapper.convertValue(v, Object.class) : null));
                out.add(compact);
            } else {
                out.add(objectMapper.convertValue(node, new TypeReference<Map<String, Object>>() {
                }));
            }
        }
        return out;
    }

    /** 节点分派：对象走原 JSON 帧，数组走紧凑短码帧。 */
    private TelemetryFrame toFrame(Object node, DeviceContext ctx) {
        if (node instanceof List<?> compact) {
            return toCompactFrame(compact, ctx);
        }
        return toFrame((Map<String, Object>) node, ctx);
    }

    /** 紧凑帧 [code, value, ts?]：短码未知即跳过该帧（fail-closed，不猜指标）。 */
    private TelemetryFrame toCompactFrame(List<?> node, DeviceContext ctx) {
        if (node.size() < 2 || node.get(0) == null || node.get(1) == null) {
            throw new BusinessException(500, "MQTT 紧凑帧须至少包含 [code, value]");
        }
        String code = str(node.get(0));
        String metric = pointMapFacade.metricOf(ctx.productId(), code);
        if (metric == null || metric.isBlank()) {
            log.warn("mqtt compact code unknown, skip: product={}, code={}, sn={}",
                    ctx.productId(), code, ctx.sn());
            return null;
        }
        return new TelemetryFrame(ctx.sn(), metric, new BigDecimal(String.valueOf(node.get(1))),
                node.size() >= 3 ? parseTs(node.get(2)) : LocalDateTime.now());
    }

    private void requireCompactContext(DeviceContext ctx) {
        if (ctx.productId() == null) {
            throw new BusinessException(400, "MQTT 紧凑上报要求设备绑定产品模板（productId 缺失）");
        }
        if (ctx.sn() == null || ctx.sn().isBlank()) {
            throw new BusinessException(400, "MQTT 紧凑上报须由 topic 携带设备 SN");
        }
        if (pointMapFacade == null) {
            throw new BusinessException(500, "MQTT 紧凑上报的物模型短码服务不可用");
        }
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

}
