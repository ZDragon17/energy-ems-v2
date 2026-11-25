package com.energy.common.support;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Best-effort inter-instance invalidations and refresh signals. The database remains authoritative. */
@Slf4j
@Component
public class ClusterSignals {

    public enum Cache { TENANT_STATUS, TENANT_MODULE, DEVICE, REGISTER_MAP, SUNSPEC_POINT_MAP, ALERT_RULE, ALERT_ACTIVITY }

    public record Eviction(Cache cache, String key) { }

    public record TelemetryTick(int frames) { }

    private final StringRedisTemplate redis;
    private final ApplicationEventPublisher events;
    private final boolean enabled;
    private final String channel;
    private final String origin = UUID.randomUUID().toString();
    private final ThreadPoolExecutor publisher = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), Thread.ofPlatform().daemon().name("cluster-signals").factory());
    private final ThreadPoolExecutor receiver = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("cluster-signal-receiver").factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    public ClusterSignals(StringRedisTemplate redis, ApplicationEventPublisher events,
                          @Value("${energy.cluster.enabled:false}") boolean enabled,
                          @Value("${energy.cluster.channel:ems:cluster:v1}") String channel) {
        this.redis = redis;
        this.events = events;
        this.enabled = enabled;
        this.channel = channel;
    }

    public void evictAfterCommit(Cache cache, String key) {
        Eviction eviction = new Eviction(cache, key);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evict(eviction);
                }
            });
        } else {
            evict(eviction);
        }
    }

    private void evict(Eviction eviction) {
        try {
            events.publishEvent(eviction);
        } catch (RuntimeException e) {
            // 同步监听器可能中断本地分发。保留远端失效与后续提交回调的执行机会。
            log.warn("event=cluster.signal.listener.failed cache={} cause={}",
                    eviction.cache(), e.getClass().getSimpleName());
        }
        publish(eviction.cache().name(), eviction.key());
    }

    /** The sender already delivered the local SSE tick. Redis carries only the frame count. */
    public void publishTelemetryTick(int frames) {
        publish("TICK", Integer.toString(frames));
    }

    private void publish(String kind, String key) {
        if (!enabled) {
            return;
        }
        try {
            publisher.execute(() -> {
                try {
                    redis.convertAndSend(channel, origin + "|" + kind + "|" + key);
                } catch (RuntimeException e) {
                    log.debug("event=cluster.signal.send.failed kind={} cause={}", kind, e.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException e) {
            log.debug("event=cluster.signal.send.dropped kind={}", kind);
        }
    }

    String channel() {
        return channel;
    }

    ThreadPoolExecutor receiverExecutor() {
        return receiver;
    }

    void receive(byte[] body) {
        if (body.length > 1024) {
            return;
        }
        String[] parts = new String(body, StandardCharsets.UTF_8).split("\\|", 3);
        if (parts.length != 3 || origin.equals(parts[0]) || parts[2].isEmpty()) {
            return;
        }
        String key = parts[2];
        try {
            if ("TICK".equals(parts[1])) {
                int frames = Integer.parseInt(key);
                if (frames > 0) {
                    events.publishEvent(new TelemetryTick(frames));
                }
            } else {
                Cache cache = Cache.valueOf(parts[1]);
                if (cache == Cache.TENANT_STATUS || cache == Cache.TENANT_MODULE || cache == Cache.REGISTER_MAP) {
                    Long.parseLong(key);
                }
                events.publishEvent(new Eviction(cache, key));
            }
        } catch (IllegalArgumentException e) {
            log.debug("event=cluster.signal.receive.invalid");
        }
    }

    @PreDestroy
    void close() {
        publisher.shutdownNow();
        receiver.shutdownNow();
    }
}
