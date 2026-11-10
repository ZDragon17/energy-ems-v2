package com.energy.workorder.eventbus;

import com.energy.common.realtime.RealtimePushService;
import com.energy.workorder.WorkOrder;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import java.util.HashMap;
import java.util.Map;

/**
 * 工单事件总线发布器：工单变更 → Kafka topic（{@code energy.workorder}）。
 *
 * <p>工单状态流转（建单/流转/派单）后的 SSE 推送从进程内直连改为经 Kafka 发布，
 * 由 {@link WorkOrderEventConsumer} 消费后推送到各实例客户端——工单变更不再
 * 绑定在写库事务线程内同步推送（下游抖动隔离）。</p>
 *
 * <p>发布失败回退直连 SSE（调用方保证在事务提交后调用），不丢失事件语义；发送全程异步，
 * 不占用写事务线程。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class WorkOrderEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final RealtimePushService realtimePushService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${energy.bus.topic-workorder:energy.workorder}")
    private String topic;

    /**
     * 发布工单变更事件（异步，不抛异常）：发送失败回调里记日志并回退直连 SSE。
     *
     * <p>修复 P1-3：原实现 {@code send(...).get(3, SECONDS)} 在调用线程同步等待 broker 确认，
     * broker 不可用时（元数据等待默认 60s）会把调用线程（事务提交后回调）拖死；
     * 现改为回调式确认，失败只记日志 + 回退。</p>
     *
     * @param order  工单
     * @param action 变更动作（建单/流转/派单）
     */
    public void publish(WorkOrder order, String action) {
        try {
            Map<String, Object> node = new HashMap<>();
            node.put("id", order.getId());
            node.put("tenantId", order.getTenantId());
            node.put("siteId", order.getSiteId());
            node.put("status", order.getStatus());
            node.put("action", action);
            String json = objectMapper.writeValueAsString(node);
            String key = order.getTenantId() + ":" + order.getId();
            // 元数据等待受 max.block.ms（TelemetryBusConfig 配 3000ms）约束；发送结果走回调
            kafkaTemplate.send(topic, key, json).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.warn("workorder bus publish failed, orderId={}, fallback 直连 SSE", order.getId(), ex);
                    fallbackDirect(order, action);
                }
            });
        } catch (Exception e) {
            log.warn("workorder bus publish failed, orderId={}, fallback 直连 SSE", order.getId(), e);
            fallbackDirect(order, action);
        }
    }

    /** 总线不可用回退：直连 SSE（调用方已保证在事务提交后发布，不再二次注册 afterCommit） */
    private void fallbackDirect(WorkOrder order, String action) {
        realtimePushService.workOrderChanged(order.getTenantId(), order.getSiteId(), order.getId(),
                order.getStatus(), action);
    }
}
