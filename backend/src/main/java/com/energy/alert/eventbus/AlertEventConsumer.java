package com.energy.alert.eventbus;

import com.energy.alert.lf.WebhookNotifier;
import com.energy.common.realtime.RealtimePushService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 告警事件总线消费者（{@code energy.alert}）。
 *
 * <p>消费组按实例 {@code energy.bus.client-id} 独立（energy-alert-ems-1 / -ems-2），
 * 双实例各自消费同一事件 → 各自推送本实例的 SSE 客户端 = 跨实例实时扇出
 * （修复高可用双实例下副实例 SSE 断流问题）；Webhook 站外通知同样在
 * 消费线程异步执行，与告警评估链完全解耦。</p>
 *
 * <p>任何下游异常不外抛：消费失败仅记日志（告警记录已在评估链落库，轮询兜底）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class AlertEventConsumer {

    private final WebhookNotifier webhookNotifier;
    private final RealtimePushService realtimePushService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 消费告警事件：执行站外通知 + SSE 推送（均为异步下游，独立于告警评估链）。
     *
     * @param payload 告警事件 JSON（见 AlertEventPublisher）
     */
    @KafkaListener(topics = "${energy.bus.topic-alert:energy.alert}",
            groupId = "energy-alert-${energy.bus.client-id:ems}")
    public void onAlert(String payload) {
        try {
            JsonNode n = objectMapper.readTree(payload);
            Long id = n.get("id").asLong();
            Long tenantId = n.get("tenantId").asLong();
            Long siteId = n.hasNonNull("siteId") ? n.get("siteId").asLong() : null;
            Long deviceId = n.hasNonNull("deviceId") ? n.get("deviceId").asLong() : null;
            Long ruleId = n.hasNonNull("ruleId") ? n.get("ruleId").asLong() : null;
            String level = n.get("level").asText();
            String metric = n.get("metric").asText();
            String message = n.get("message").asText();
            String rawValue = n.hasNonNull("value") ? n.get("value").asText() : null;
            Object value = rawValue == null ? null : parseValue(rawValue);

            // 站外通知（webhook 在消费线程执行，慢/挂不占告警评估线程）
            try {
                webhookNotifier.send(tenantId, siteId, id, ruleId, level, metric, value, message);
            } catch (Exception e) {
                log.warn("alert webhook notify failed(consumed): alertId={}", id, e);
            }
            // SSE 推送（本实例客户端）
            try {
                realtimePushService.alertFired(tenantId, siteId, deviceId, ruleId, id, level, metric, value, message);
            } catch (Exception e) {
                log.warn("alert realtime push failed(consumed): alertId={}", id, e);
            }
        } catch (Exception e) {
            log.warn("alert event consume failed: payload={}", payload, e);
        }
    }

    /** 宽松数值解析：失败按原字符串传递 */
    private static Object parseValue(String raw) {
        try {
            if (raw.contains(".")) {
                return Double.parseDouble(raw);
            }
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return raw;
        }
    }
}
