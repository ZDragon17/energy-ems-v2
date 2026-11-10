package com.energy.iot.bus;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;

import java.util.HashMap;
import java.util.Map;

/**
 * 遥测消息总线配置（Kafka，KRaft 单节点即可满足接入层→业务层的解耦）。
 *
 * <p>开关 {@code energy.bus.enabled=true} 时装配：接入层（MQTT/HTTP 直连）把遥测
 * 帧发布到 Kafka topic {@code energy.telemetry.raw}，由 {@link TelemetryBusConsumer}
 * 消费落库并触发告警/SSE——高频写入不再直连下游，告警风暴与写放大被总线削峰。</p>
 *
 * <p>关闭（默认）时行为与历史一致：接入层直连 {@code TelemetryService.report}。</p>
 */
@Slf4j
@Configuration
@EnableKafka
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class TelemetryBusConfig {

    @Value("${energy.bus.bootstrap-servers:127.0.0.1:9092}")
    private String bootstrapServers;

    @Value("${energy.bus.client-id:energy-admin-bus}")
    private String clientId;

    /**
     * 遥测总线生产者：小批量（linger 20ms）降低 topic 写入次数。
     *
     * @return KafkaTemplate
     */
    @Bean
    public ProducerFactory<String, String> telemetryProducerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.CLIENT_ID_CONFIG, clientId);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.ACKS_CONFIG, "1");
        props.put(ProducerConfig.RETRIES_CONFIG, 3);
        // broker 故障时 send() 的元数据等待上限（默认 60s 会占满调用线程，P1-3 修正）
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3000);
        props.put(ProducerConfig.LINGER_MS_CONFIG, 20);
        props.put(ProducerConfig.BATCH_SIZE_CONFIG, 16384);
        props.put(ProducerConfig.BUFFER_MEMORY_CONFIG, 33554432L);
        log.info("telemetry kafka producer factory: bootstrap={}", bootstrapServers);
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, String> telemetryKafkaTemplate(ProducerFactory<String, String> factory) {
        return new KafkaTemplate<>(factory);
    }
}
