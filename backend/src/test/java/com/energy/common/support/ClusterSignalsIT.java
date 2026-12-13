package com.energy.common.support;

import com.energy.common.observability.BusinessMetrics;
import com.energy.common.spi.DeviceKeyVerifier;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.DeviceStateWriter;
import com.energy.device.service.TelemetryBuffer;
import com.energy.device.service.TelemetryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 独立 Spring 上下文之间经真实 Redis 投递信号。测试通道和 key 都使用随机后缀。 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = DataRedisAutoConfiguration.class, initializers = ConfigDataApplicationContextInitializer.class)
@TestPropertySource(properties = "spring.data.redis.database=15")
class ClusterSignalsIT {

    @Autowired
    private StringRedisTemplate redis;

    @Test
    void evictionWaitsForCommitAndRedisFansOutWithoutEcho() throws InterruptedException {
        String channel = "it:cluster:" + UUID.randomUUID();
        try (Node a = node(channel); Node b = node(channel)) {
            var eviction = new ClusterSignals.Eviction(ClusterSignals.Cache.DEVICE, "IT-DEVICE");
            TransactionSynchronizationManager.initSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                a.signals().evictAfterCommit(eviction.cache(), eviction.key());
                assertNull(a.received().poll());
                assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
                TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            } finally {
                TransactionSynchronizationManager.clear();
            }
            assertEquals(eviction, a.next());
            assertEquals(eviction, b.next());

            b.signals().publishTelemetryTick(17);
            assertEquals(new ClusterSignals.TelemetryTick(17), a.next());
            a.signals().publishTelemetryTick(18);
            assertEquals(new ClusterSignals.TelemetryTick(18), b.next());

            // 两次发送均已到达 Redis。哨兵经过同一通道和串行接收队列，
            // 如果 A 收到了自身的 18，下一条就会是回声而非 19。
            redis.convertAndSend(channel, "it-probe|TICK|19");
            assertEquals(new ClusterSignals.TelemetryTick(19), a.next(), "A 不应收到自身信号的回声");
            assertEquals(new ClusterSignals.TelemetryTick(19), b.next(), "B 不应收到自身信号的回声");
        }
    }

    @Test
    void localListenerFailureStillAllowsLaterCommitCallbackAndRemoteEviction() throws InterruptedException {
        String channel = "it:cluster:" + UUID.randomUUID();
        try (Node a = node(channel); Node b = node(channel)) {
            var eviction = new ClusterSignals.Eviction(ClusterSignals.Cache.TENANT_STATUS, "1");
            var calls = new java.util.concurrent.CopyOnWriteArrayList<String>();
            a.context().addApplicationListener(event -> {
                if (event instanceof PayloadApplicationEvent<?> payload && eviction.equals(payload.getPayload())) {
                    calls.add("listener");
                    throw new IllegalStateException("test listener failure");
                }
            });
            TransactionSynchronizationManager.initSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                a.signals().evictAfterCommit(eviction.cache(), eviction.key());
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        calls.add("later callback");
                    }
                });
                TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            } finally {
                TransactionSynchronizationManager.clear();
            }
            assertEquals(List.of("listener", "later callback"), calls);
            assertEquals(eviction, b.next());
        }
    }

    @Test
    void redisLeaseExcludesSecondOwnerAndOldReleaseCannotDeleteSuccessor() {
        String key = "it:lease:" + UUID.randomUUID();
        LeaseLock first = new LeaseLock(redis);
        LeaseLock second = new LeaseLock(redis);
        Duration ttl = Duration.ofSeconds(30);
        try {
            assertTrue(first.tryWithLease(key, ttl, () -> {
                assertFalse(second.tryWithLease(key, ttl, () -> { throw new AssertionError("租约仍有效"); }));
                // 模拟第一份租约到期后另一实例接管。
                redis.opsForValue().set(key, "successor", ttl);
            }));
            assertEquals("successor", redis.opsForValue().get(key));
            redis.delete(key);
            assertTrue(second.tryWithLease(key, ttl, () -> {}));
            assertFalse(Boolean.TRUE.equals(redis.hasKey(key)));
        } finally {
            redis.delete(key);
        }
    }

    @Test
    void acceptedRealFrameMakesRemoteSimulatorYieldAfterBatchFlush() {
        String sn = "IT-YIELD-" + UUID.randomUUID();
        TelemetryService ingress = telemetryService();
        TelemetryService simulator = telemetryService();
        TelemetryReportRequest frame = new TelemetryReportRequest();
        frame.setSn(sn);
        frame.setMetric("chargingPower");
        frame.setValue(BigDecimal.ONE);
        try {
            ingress.reportFromSimulator(frame);
            ReflectionTestUtils.invokeMethod(ingress, "flushYieldMarkers");
            assertEquals(Set.of(), simulator.recentlyExternallyReported(List.of(sn)));

            ingress.report(frame);
            assertEquals(Set.of(), simulator.recentlyExternallyReported(List.of(sn)));
            ReflectionTestUtils.invokeMethod(ingress, "flushYieldMarkers");
            assertEquals(Set.of(sn), simulator.recentlyExternallyReported(List.of(sn)));
            long ttl = redis.getExpire("sim:yield:" + sn, TimeUnit.SECONDS);
            assertTrue(ttl > 0 && ttl <= 600);
        } finally {
            redis.delete("sim:yield:" + sn);
        }
    }

    private TelemetryService telemetryService() {
        TelemetryBuffer buffer = mock(TelemetryBuffer.class);
        when(buffer.offer(any())).thenReturn(true);
        TelemetryService service = new TelemetryService(buffer, mock(DeviceStateWriter.class),
                mock(DeviceKeyVerifier.class), mock(BusinessMetrics.class), redis);
        ReflectionTestUtils.setField(service, "clusterEnabled", true);
        return service;
    }

    private Node node(String channel) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        try {
            TestPropertyValues.of("energy.cluster.enabled=true", "energy.cluster.channel=" + channel)
                    .applyTo(context);
            LettuceConnectionFactory parentFactory = (LettuceConnectionFactory) redis.getConnectionFactory();
            context.registerBean(LettuceConnectionFactory.class,
                    () -> new LettuceConnectionFactory(parentFactory.getStandaloneConfiguration(),
                            parentFactory.getClientConfiguration()));
            context.registerBean(StringRedisTemplate.class,
                    () -> new StringRedisTemplate(context.getBean(LettuceConnectionFactory.class)));
            context.register(ClusterSignals.class, ClusterSignalConfig.class);
            BlockingQueue<Object> received = new LinkedBlockingQueue<>();
            context.addApplicationListener(event -> {
                if (event instanceof PayloadApplicationEvent<?> payload
                        && (payload.getPayload() instanceof ClusterSignals.Eviction
                        || payload.getPayload() instanceof ClusterSignals.TelemetryTick)) {
                    received.add(payload.getPayload());
                }
            });
            context.refresh();
            return new Node(context, context.getBean(ClusterSignals.class), received);
        } catch (RuntimeException e) {
            context.close();
            throw e;
        }
    }

    private record Node(AnnotationConfigApplicationContext context, ClusterSignals signals,
                        BlockingQueue<Object> received) implements AutoCloseable {
        Object next() throws InterruptedException {
            return received.poll(5, TimeUnit.SECONDS);
        }

        @Override
        public void close() {
            context.close();
        }
    }
}
