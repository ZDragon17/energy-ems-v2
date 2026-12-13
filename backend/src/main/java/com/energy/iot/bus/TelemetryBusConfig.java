package com.energy.iot.bus;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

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
@Configuration
@EnableKafka
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class TelemetryBusConfig {

    @Value("${energy.bus.bootstrap-servers:127.0.0.1:9092}")
    private String bootstrapServers;

    @Value("${energy.bus.client-id:energy-admin-bus}")
    private String clientId;

    @Bean
    ConcurrentKafkaListenerContainerFactory<Object, Object> telemetryListenerContainerFactory(
            ConsumerFactory<Object, Object> consumerFactory) {
        var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
        factory.setConsumerFactory(consumerFactory);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        // 拒收的记录留在容器里，在轮询之间重投，避免写库长期不可用时触发 max.poll.interval。
        var retry = new DefaultErrorHandler(new FixedBackOff(250, FixedBackOff.UNLIMITED_ATTEMPTS));
        retry.setClassifications(Map.of(TelemetryBusConsumer.BufferFullException.class, true), false);
        retry.setSeekAfterError(false);
        factory.setCommonErrorHandler(retry);
        return factory;
    }

    /**
     * 遥测总线生产者：小批量（linger 20ms）降低 topic 写入次数。
     *
     * @return KafkaTemplate
     */
    @Bean
    @Primary
    public ProducerFactory<String, String> telemetryProducerFactory() {
        return new DefaultKafkaProducerFactory<>(producerProperties());
    }

    private Map<String, Object> producerProperties() {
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
        return props;
    }

    @Bean
    @Primary
    public KafkaTemplate<String, String> telemetryKafkaTemplate(ProducerFactory<String, String> factory) {
        return new KafkaTemplate<>(factory);
    }

    @Bean
    public DefaultKafkaProducerFactory<String, String> workOrderOutboxProducerFactory() {
        Map<String, Object> props = producerProperties();
        props.put(ProducerConfig.CLIENT_ID_CONFIG, clientId + "-workorder-outbox");
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        // 使单次 broker 交付窗口贴近中继等待上限，减少超时后仍在后台发送的窗口。
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 2500);
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 5000);
        return new DefaultKafkaProducerFactory<>(props);
    }

    @Bean
    public KafkaTemplate<String, String> workOrderOutboxKafkaTemplate(
            @Qualifier("workOrderOutboxProducerFactory")
            ProducerFactory<String, String> factory) {
        return new KafkaTemplate<>(factory);
    }
}
