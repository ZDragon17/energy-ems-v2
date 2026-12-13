package com.energy.common.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 周期任务的 Redis 租约。租约到期后其他实例可以接管，任务自身仍需保证重复执行安全。
 */
@Slf4j
@Component
public class LeaseLock {

    private static final DefaultRedisScript<Long> RELEASE_IF_OWNED = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;

    public LeaseLock(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 返回 true 表示任务已执行。Redis 故障时放行，其他实例持有租约时跳过。
     */
    public boolean tryWithLease(String key, Duration ttl, Runnable task) {
        if (redis == null) {
            task.run();
            return true;
        }
        String token = UUID.randomUUID().toString();
        Boolean acquired;
        try {
            acquired = redis.opsForValue().setIfAbsent(key, token, ttl);
        } catch (RuntimeException e) {
            log.warn("event=lease.acquire.degraded key={} cause={}", key, e.getClass().getSimpleName());
            task.run();
            return true;
        }
        if (!Boolean.TRUE.equals(acquired)) {
            return false;
        }
        try {
            task.run();
        } finally {
            release(key, token);
        }
        return true;
    }

    private void release(String key, String token) {
        try {
            redis.execute(RELEASE_IF_OWNED, List.of(key), token);
        } catch (RuntimeException e) {
            // Redis 暂时不可用时由 TTL 释放。
            log.debug("event=lease.release.degraded key={} cause={}", key, e.getClass().getSimpleName());
        }
    }
}
