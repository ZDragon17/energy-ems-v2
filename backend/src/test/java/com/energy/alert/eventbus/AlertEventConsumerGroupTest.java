package com.energy.alert.eventbus;

import org.junit.jupiter.api.Test;
import org.springframework.kafka.annotation.KafkaListener;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 告警总线消费组契约（v4.1 §3）。
 *
 * <p>两个监听器的分组语义不同，直接决定双实例下"发几次"：</p>
 * <ul>
 *   <li>SSE 扇出：按实例 client-id 分组 → 每实例各收一份 → 本实例 SSE 客户端都能收到；</li>
 *   <li>Webhook：固定共享组 → 组内只一个成员处理 → 站外通知一次，不随实例数翻倍。</li>
 * </ul>
 *
 * <p>分组写错（两个监听器同组）会导致站外通知丢失；写反（都用 per-instance 组）会导致
 * 每实例各发一次 webhook = 双实例双发。本组锁定这两个事实。</p>
 */
class AlertEventConsumerGroupTest {

    @Test
    void sseListenerUsesPerInstanceGroup() throws Exception {
        KafkaListener listener = AlertEventConsumer.class
                .getDeclaredMethod("onAlert", String.class).getAnnotation(KafkaListener.class);
        assertNotNull(listener);
        assertTrue(listener.groupId().contains("energy.bus.client-id"),
                "SSE 监听器必须按实例 client-id 分组，否则跨实例扇出失效: " + listener.groupId());
    }

    @Test
    void webhookListenerUsesFixedSharedGroup() throws Exception {
        KafkaListener listener = AlertEventConsumer.class
                .getDeclaredMethod("onAlertWebhook", String.class).getAnnotation(KafkaListener.class);
        assertNotNull(listener);
        assertEquals(AlertEventConsumer.WEBHOOK_GROUP, listener.groupId());
        assertEquals("ems-alert-webhook", listener.groupId(),
                "webhook 共享组名是代码常量（零配置），改名会让新旧实例并行投递");
        assertNotEquals(listener.groupId(),
                AlertEventConsumer.class.getDeclaredMethod("onAlert", String.class)
                        .getAnnotation(KafkaListener.class).groupId(),
                "SSE 与 webhook 不得共用同一组：否则站外通知会漏发");
    }

    @Test
    void webhookGroupIsNotDerivedFromInstanceIdentity() {
        String group = AlertEventConsumer.WEBHOOK_GROUP;
        assertFalse(group.contains("$") || group.contains("{"),
                "共享组名不得含占位符（会随配置漂移，新旧实例落入不同组 = webhook 双发）: " + group);
        assertFalse(group.contains("client-id"),
                "共享组名不得掺入实例标识，否则退化为 per-instance 组 = webhook 双发: " + group);
    }

    /** 首次启动只从新事件开始：避免新部署的组把历史告警整批补发到站外。 */
    @Test
    void webhookListenerStartsFromLatestOnFirstBoot() throws Exception {
        KafkaListener listener = AlertEventConsumer.class
                .getDeclaredMethod("onAlertWebhook", String.class).getAnnotation(KafkaListener.class);
        assertNotNull(listener);
        assertTrue(Arrays.asList(listener.properties()).contains("auto.offset.reset=latest"),
                "webhook 共享组须显式 latest，全局默认 earliest 会在新组首启时重放历史告警");
    }
}
