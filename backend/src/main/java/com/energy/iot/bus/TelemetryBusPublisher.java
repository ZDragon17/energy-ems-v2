package com.energy.iot.bus;

import com.energy.device.decoder.TelemetryFrame;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 遥测总线发布器：接入层帧 → Kafka topic（{@code energy.telemetry.raw}）。
 *
 * <p>以 SN 为 key（同一设备的帧保持分区内有序，消费端按序落库）；
 * payload 为 {@code {sn, metric, value, ts}} 单帧 JSON，与 MQTT JSON 报文同构，
 * 便于链路各端（设备→broker→总线→落库）复用同一协议语义。</p>
 *
 * <p>发布失败返回 false（不抛异常）：调用方负责 fallback 直连落库，总线故障
 * 不阻断遥测主链路（削峰可用，不可用则退化为直连，符合降级语义）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class TelemetryBusPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${energy.bus.topic-telemetry:energy.telemetry.raw}")
    private String topic;

    /**
     * 批量发布遥测帧（保序，首败即停）。
     *
     * <p>失败即短路：broker 宕机时逐帧各等 3s 超时会阻塞 mqtt-in 线程分钟级；
     * 返回已成功发布的前缀长度，调用方只对未发布余量走直连兜底——已入 Kafka 的帧
     * 不重复直连（device_telemetry 无唯一约束，双写即双计）。</p>
     *
     * @param frames 遥测帧列表
     * @return 连续成功发布的帧数（0..frames.size()）
     */
    public int publishAll(List<TelemetryFrame> frames) {
        if (frames == null || frames.isEmpty()) {
            return 0;
        }
        int ok = 0;
        for (TelemetryFrame f : frames) {
            if (!publish(f)) {
                log.warn("telemetry bus publish partial failed: {}/{}", ok, frames.size());
                return ok;
            }
            ok++;
        }
        return ok;
    }

    /**
     * 发布单帧。
     *
     * @param frame 遥测帧
     * @return 是否成功（发送确认）
     */
    public boolean publish(TelemetryFrame frame) {
        try {
            Map<String, Object> node = new HashMap<>();
            node.put("sn", frame.sn());
            node.put("metric", frame.metric());
            node.put("value", frame.value());
            node.put("ts", frame.ts() == null
                    ? System.currentTimeMillis()
                    : frame.ts().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
            String json = objectMapper.writeValueAsString(node);
            kafkaTemplate.send(topic, frame.sn(), json)
                    .get(3, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            log.error("telemetry bus publish failed, sn={}, metric={}, topic={}",
                    frame.sn(), frame.metric(), topic, e);
            return false;
        }
    }
}
