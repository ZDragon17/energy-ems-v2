package com.energy.iot.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * MQTT 订阅主题计算（v4.1 §3）。
 *
 * <p>共享订阅是双实例去重的关键：普通订阅在 EMQX 上广播，同一帧会被两个实例各收一次
 * → 双计。本组锁定主题串的精确形态，避免配置写错后静默退回广播语义。</p>
 */
class MqttConfigSubscriptionTest {

    private MqttConfig config(String group, String suffix) {
        MqttConfig cfg = new MqttConfig();
        ReflectionTestUtils.setField(cfg, "telemetryTopic", "energy/+/telemetry");
        ReflectionTestUtils.setField(cfg, "shareGroup", group);
        ReflectionTestUtils.setField(cfg, "clientIdSuffix", suffix);
        return cfg;
    }

    @Test
    void blankGroupKeepsPlainSubscription() {
        assertEquals("energy/+/telemetry", config("", "").subscriptionTopic());
        assertEquals("energy/+/telemetry", config("   ", "-a").subscriptionTopic());
    }

    @Test
    void nonBlankGroupUsesSharedSubscriptionPrefix() {
        assertEquals("$share/ems-prod/energy/+/telemetry", config("ems-prod", "-a").subscriptionTopic());
    }

    @Test
    void sharedSubscriptionRequiresUniqueClientSuffix() {
        // 无后缀会让两实例用同一 clientId 互踢（重连风暴），此时共享订阅不可用
        assertThrows(IllegalArgumentException.class, () -> config("ems-prod", "").subscriptionTopic());
        assertThrows(IllegalArgumentException.class, () -> config("ems-prod", "  ").subscriptionTopic());
    }

    @Test
    void sharedGroupNameRejectsTopicInjectionCharacters() {
        assertThrows(IllegalArgumentException.class, () -> config("ems/prod", "-a").subscriptionTopic());
        assertThrows(IllegalArgumentException.class, () -> config("ems prod", "-a").subscriptionTopic());
    }
}
