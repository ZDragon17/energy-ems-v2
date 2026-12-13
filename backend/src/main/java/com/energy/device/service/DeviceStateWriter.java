package com.energy.device.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 设备实时状态缓存写入（复核 R02 拆分）。
 *
 * <p>拆出独立 bean 的原因：{@code @CircuitBreaker} 注解走 Spring AOP 代理，
 * 同类自调用（TelemetryService.doReport → this.writeStateWithBreaker）不经过代理，
 * 断路器永远不计数/不开闸——Redis 故障时仍逐帧等待超时。拆 bean 后调用跨代理边，
 * 状态机 CLOSED→OPEN→HALF_OPEN 才真实生效。</p>
 *
 * <p>put+expire 非原子：expire 失败（连接断/进程异常）会留下永不过期的脏状态 key，
 * 实时面板从此永远读到陈旧值——expire 失败即删除补偿，宁可丢实时缓存也不留脏数据。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeviceStateWriter {

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * 状态写经 redisState 断路器（failureRate>50% 开闸 10s，半开 3 次探测恢复）。
     *
     * @param sn             设备 SN
     * @param metric         指标名
     * @param plainValue     状态值（十进制字符串）
     * @param stateTtlSeconds 过期秒数
     */
    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(name = "redisState", fallbackMethod = "writeStateFallback")
    public void writeState(String sn, String metric, String plainValue, long stateTtlSeconds) {
        String key = DeviceInstanceService.STATE_KEY_PREFIX + sn;
        stringRedisTemplate.opsForHash().put(key, metric, plainValue);
        try {
            stringRedisTemplate.expire(key, Duration.ofSeconds(stateTtlSeconds));
        } catch (Exception e) {
            stringRedisTemplate.delete(key);
            throw e;
        }
    }

    /**
     * 断路器 fallback：Redis 异常时静默降级（返回值无意义，仅承接签名）。
     */
    void writeStateFallback(String sn, String metric, String plainValue, long stateTtlSeconds, Throwable t) {
        log.debug("redis state write fallback, sn={}, cause={}", sn, t.getMessage());
    }
}
