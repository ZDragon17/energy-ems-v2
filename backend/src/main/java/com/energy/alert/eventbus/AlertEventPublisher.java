package com.energy.alert.eventbus;

import com.energy.alert.entity.AlertRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 告警事件总线发布器：告警评估链 → Kafka topic（{@code energy.alert}）。
 *
 * <p>七项差距中"告警风暴、写放大、下游抖动"的解耦落点：告警触发后的下游
 * （SSE 实时推送、Webhook 站外通知）从告警评估线程内同步直连，改为经 Kafka
 * 发布事件、由 {@link AlertEventConsumer} 在独立消费线程执行——webhook 慢/挂
 * 不再拖住告警评估链（削峰解耦）。</p>
 *
 * <p>发布失败返回 false（不抛异常）：调用方（NotifyNode）fallback 直连，
 * 总线故障不阻断告警落库主链路。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class AlertEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${energy.bus.topic-alert:energy.alert}")
    private String topic;

    /**
     * 发布告警触发事件。
     *
     * @param rec 已落库的告警记录（含自增 id）
     * @return 是否发送确认
     */
    public boolean publish(AlertRecord rec) {
        try {
            Map<String, Object> node = new HashMap<>();
            node.put("id", rec.getId());
            node.put("tenantId", rec.getTenantId());
            node.put("siteId", rec.getSiteId());
            node.put("deviceId", rec.getDeviceId());
            node.put("ruleId", rec.getRuleId());
            node.put("level", rec.getLevel());
            node.put("metric", rec.getMetric());
            node.put("value", rec.getValue());
            node.put("message", rec.getMessage());
            String json = objectMapper.writeValueAsString(node);
            String key = rec.getTenantId() + ":" + rec.getId();
            kafkaTemplate.send(topic, key, json).get(3, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            log.error("alert bus publish failed, alertId={}, topic={}", rec.getId(), topic, e);
            return false;
        }
    }
}
