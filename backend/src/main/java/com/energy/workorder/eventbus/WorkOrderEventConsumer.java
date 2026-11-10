package com.energy.workorder.eventbus;

import com.energy.common.realtime.RealtimePushService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 工单事件总线消费者（{@code energy.workorder}）。
 *
 * <p>消费组按实例独立（energy-workorder-ems-1 / -ems-2）：双实例各自消费
 * 同一工单变更事件并推送给本实例 SSE 客户端 = 跨实例扇出。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class WorkOrderEventConsumer {

    private final RealtimePushService realtimePushService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 消费工单变更事件 → 本实例 SSE 推送。
     *
     * @param payload 工单事件 JSON（见 WorkOrderEventPublisher）
     */
    @KafkaListener(topics = "${energy.bus.topic-workorder:energy.workorder}",
            groupId = "energy-workorder-${energy.bus.client-id:ems}")
    public void onWorkOrder(String payload) {
        try {
            JsonNode n = objectMapper.readTree(payload);
            Long id = n.get("id").asLong();
            Long tenantId = n.get("tenantId").asLong();
            Long siteId = n.hasNonNull("siteId") ? n.get("siteId").asLong() : null;
            String status = n.get("status").asText();
            String action = n.get("action").asText();
            realtimePushService.workOrderChanged(tenantId, siteId, id, status, action);
        } catch (Exception e) {
            log.warn("workorder event consume failed: payload={}", payload, e);
        }
    }
}
