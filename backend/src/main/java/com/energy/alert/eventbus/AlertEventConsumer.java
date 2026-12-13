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
 * 告警事件总线消费者（{@code energy.alert}）——双监听器分工（v4.1 §3）。
 *
 * <p>SSE 扇出：消费组按实例 {@code energy.bus.client-id} 独立（energy-alert-ems-1 / -ems-2），
 * 双实例各自消费同一事件 → 各自推送本实例的 SSE 客户端 = 跨实例实时扇出。</p>
 *
 * <p>Webhook 站外通知：固定共享组 {@code ems-alert-webhook}（代码常量、零配置）。
 * Kafka 在同一组内为每个分区只分配一个消费者，所以正常情况下每条事件只由一个实例发出。
 * 重平衡和重试窗口可能导致重复投递，接收方应按 alert id 幂等；进程在异步 HTTP 发送期间中断时，
 * 接收方可能漏收。</p>
 *
 * <p>任何下游异常不外抛：消费失败仅记日志（告警记录已在评估链落库，轮询兜底）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class AlertEventConsumer {

    /** webhook 共享组名：代码常量、不提供配置项（v4.1 §3 单一契约）。 */
    static final String WEBHOOK_GROUP = "ems-alert-webhook";

    private final WebhookNotifier webhookNotifier;
    private final RealtimePushService realtimePushService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * SSE 扇出消费（per-instance 组）：推送本实例客户端，webhook 不在此路径。
     *
     * @param payload 告警事件 JSON（见 AlertEventPublisher）
     */
    @KafkaListener(topics = "${energy.bus.topic-alert:energy.alert}",
            groupId = "energy-alert-${energy.bus.client-id:ems}")
    public void onAlert(String payload) {
        try {
            AlertEvent ev = parse(payload);
            // SSE 推送（本实例客户端）
            try {
                realtimePushService.alertFired(ev.tenantId(), ev.siteId(), ev.deviceId(),
                        ev.ruleId(), ev.id(), ev.level(), ev.metric(), ev.value(), ev.message());
            } catch (Exception e) {
                log.warn("alert realtime push failed(consumed): alertId={}", ev.id(), e);
            }
        } catch (Exception e) {
            log.warn("alert event consume failed: payload={}", payload, e);
        }
    }

    /**
     * 共享组负责 webhook 分配，首次启动从新事件开始，后续按已提交位移续读。
     */
    @KafkaListener(topics = "${energy.bus.topic-alert:energy.alert}", groupId = WEBHOOK_GROUP,
            properties = "auto.offset.reset=latest")
    public void onAlertWebhook(String payload) {
        try {
            AlertEvent ev = parse(payload);
            try {
                webhookNotifier.send(ev.tenantId(), ev.siteId(), ev.id(), ev.ruleId(),
                        ev.level(), ev.metric(), ev.value(), ev.message());
            } catch (Exception e) {
                // event= 键入 logdiag PLAYBOOK（alert.webhook.failed），诊断端点可见
                log.warn("alert webhook notify failed(consumed): alertId={} event=alert.webhook.failed",
                        ev.id(), e);
            }
        } catch (Exception e) {
            log.warn("alert webhook consume failed: payload={} event=alert.webhook.failed", payload, e);
        }
    }

    /** 事件载荷解析（两监听器共用）。 */
    private AlertEvent parse(String payload) throws Exception {
        JsonNode n = objectMapper.readTree(payload);
        String rawValue = n.hasNonNull("value") ? n.get("value").asText() : null;
        return new AlertEvent(
                n.get("id").asLong(),
                n.get("tenantId").asLong(),
                n.hasNonNull("siteId") ? n.get("siteId").asLong() : null,
                n.hasNonNull("deviceId") ? n.get("deviceId").asLong() : null,
                n.hasNonNull("ruleId") ? n.get("ruleId").asLong() : null,
                n.get("level").asText(),
                n.get("metric").asText(),
                rawValue == null ? null : parseValue(rawValue),
                n.get("message").asText());
    }

    /** 解析后的事件字段（内部值对象）。 */
    private record AlertEvent(Long id, Long tenantId, Long siteId, Long deviceId, Long ruleId,
                              String level, String metric, Object value, String message) {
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
