package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.TelemetryService;
import com.energy.iot.bus.TelemetryBusPublisher;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

@EnabledIfEnvironmentVariable(named = "HSCALE_KAFKA_BOOTSTRAP", matches = "127\\.0\\.0\\.1:[0-9]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "energy.bus.enabled=true", "energy.simulator.enabled=false", "mqtt.enabled=false",
        "energy.billing.schedule-enabled=false"
})
class KafkaTelemetryBrokerIT extends AbstractIT {

    private static final String ID = "it-kafka-" + UUID.randomUUID();
    private static final String BOOTSTRAP = System.getenv("HSCALE_KAFKA_BOOTSTRAP");
    private static final String TELEMETRY_TOPIC = ID + ".telemetry";

    @Autowired
    private TelemetryBusPublisher publisher;
    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;
    @MockitoSpyBean
    private TelemetryService telemetryService;

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> BOOTSTRAP);
        registry.add("energy.bus.bootstrap-servers", () -> BOOTSTRAP);
        registry.add("energy.bus.group", () -> ID);
        registry.add("energy.bus.client-id", () -> ID);
        registry.add("energy.bus.topic-telemetry", () -> TELEMETRY_TOPIC);
        registry.add("energy.bus.topic-workorder", () -> ID + ".workorder");
        registry.add("energy.bus.topic-alert", () -> ID + ".alert");
    }

    @Test
    void applicationPublishesAndConsumesAFrameThroughTheBroker() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP))) {
            // a subscribed listener may have already caused topic creation
            if (!admin.listTopics().names().get(10, TimeUnit.SECONDS).contains(TELEMETRY_TOPIC)) {
                try {
                    admin.createTopics(List.of(new NewTopic(TELEMETRY_TOPIC, 1, (short) 1)))
                            .all().get(10, TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException e) {
                    if (!(e.getCause() instanceof org.apache.kafka.common.errors.TopicExistsException)) {
                        throw e;
                    }
                }
            }
        }
        Long siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id,name,type) VALUES (1,?,'factory') RETURNING id", Long.class, ID);
        try {
            jdbcTemplate.update("""
                    INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol,status)
                    VALUES (1,?,3,?,?,'mqtt','online')
                    """, siteId, ID, ID);
            BigDecimal value = new BigDecimal("12.75");
            assertThat(publisher.publish(new TelemetryFrame(ID, "activePower", value, LocalDateTime.now()))).isTrue();
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                    assertThat(jdbcTemplate.queryForList("""
                            SELECT value FROM device_telemetry WHERE device_sn = ? AND metric = 'activePower'
                            """, BigDecimal.class, ID))
                            .singleElement().satisfies(stored -> assertThat(stored).isEqualByComparingTo(value)));
        } finally {
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", ID);
            jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", ID);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
        }
    }

    @Test
    void keepsOffsetUncommittedDuringOverloadAndResumesAtRejectedFrame() throws Exception {
        String sn = ID + "-retry";
        Long siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id,name,type) VALUES (1,?,'factory') RETURNING id", Long.class, sn);
        AtomicBoolean full = new AtomicBoolean(true);
        AtomicInteger acceptedPrefixAttempts = new AtomicInteger();
        AtomicInteger rejections = new AtomicInteger();
        doAnswer(invocation -> {
            TelemetryReportRequest frame = invocation.getArgument(0);
            if (sn.equals(frame.getSn())) {
                if ("activePower".equals(frame.getMetric())) {
                    acceptedPrefixAttempts.incrementAndGet();
                }
                if ("temperature".equals(frame.getMetric()) && full.get()) {
                    rejections.incrementAndGet();
                    throw new BusinessException(507, "test buffer full");
                }
            }
            return invocation.callRealMethod();
        }).when(telemetryService).reportFromBroker(any(), eq("kafka"));
        try (AdminClient admin = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP))) {
            jdbcTemplate.update("""
                    INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol,status)
                    VALUES (1,?,3,?,?,'mqtt','online')
                    """, siteId, sn, sn);
            String payload = """
                    [{"sn":"%s","metric":"activePower","value":12.75},
                     {"sn":"%s","metric":"temperature","value":20},
                     {"sn":"%s","metric":"voltage","value":230}]
                    """.formatted(sn, sn, sn);
            var record = kafkaTemplate.send(TELEMETRY_TOPIC, sn, payload)
                    .get(10, TimeUnit.SECONDS).getRecordMetadata();
            var partition = new TopicPartition(record.topic(), record.partition());

            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(rejections.get()).isGreaterThan(1));
            var committed = admin.listConsumerGroupOffsets(ID).partitionsToOffsetAndMetadata()
                    .get(10, TimeUnit.SECONDS).get(partition);
            assertThat(committed == null || committed.offset() <= record.offset()).isTrue();
            full.set(false);

            await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                    assertThat(jdbcTemplate.queryForList(
                            "SELECT metric FROM device_telemetry WHERE device_sn = ?", String.class, sn))
                            .containsExactlyInAnyOrder("activePower", "temperature", "voltage"));
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                var offset = admin.listConsumerGroupOffsets(ID).partitionsToOffsetAndMetadata()
                        .get(5, TimeUnit.SECONDS).get(partition);
                assertThat(offset).isNotNull();
                assertThat(offset.offset()).isEqualTo(record.offset() + 1);
            });
            assertThat(acceptedPrefixAttempts.get()).isEqualTo(1);
        } finally {
            full.set(false);
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
            jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", sn);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
        }
    }
}
