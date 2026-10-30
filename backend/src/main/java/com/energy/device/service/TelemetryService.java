package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Set;

/**
 * 遥测上报入口：校验设备注册 → 入批量缓冲 → 写 Redis 实时状态缓存。
 *
 * <p>时序落库/心跳刷新/告警评估统一由 {@link TelemetryBuffer} 定时批量执行，
 * 本方法保持 O(1) 快速返回，不阻塞入站线程。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelemetryService {

    private final DeviceInstanceMapper deviceInstanceMapper;
    private final TelemetryBuffer telemetryBuffer;
    private final StringRedisTemplate stringRedisTemplate;

    /** 需要进入实时状态缓存的指标白名单 */
    private static final Set<String> STATE_METRICS = Set.of("soc", "activePower", "temperature");

    /** Redis 状态缓存 TTL（秒） */
    @org.springframework.beans.factory.annotation.Value("${energy.redis-state-ttl-seconds:5}")
    private long stateTtlSeconds;

    /**
     * 接收一帧遥测（快速路径）。
     *
     * @param req 上报请求
     */
    public void report(TelemetryReportRequest req) {
        // 校验注册并入批量缓冲（未知 SN 直接拒绝）
        if (!telemetryBuffer.offer(req)) {
            throw new com.energy.common.exception.BusinessException(404, "设备未注册: " + req.getSn());
        }

        // 白名单指标写入 Redis 状态缓存（M4.3 熔断降级：Redis 故障只丢实时状态缓存，
        // 遥测落库主链路不受影响，断路器半开自动探测恢复）
        if (STATE_METRICS.contains(req.getMetric())) {
            try {
                writeStateWithBreaker(req);
            } catch (io.github.resilience4j.circuitbreaker.CallNotPermittedException e) {
                // 断路器 OPEN：直接跳过，不打日志洪水（每窗口只记录一次的状态由 micrometer 承担）
            } catch (Exception e) {
                // Redis 其他异常：吞掉但不装看不见——低频记录，主链路继续
                log.debug("redis state write degraded, sn={} metric={}", req.getSn(), req.getMetric());
            }
        }
    }

    /**
     * 状态写经 redisState 断路器（failureRate>50% 开闸 10s，半开 3 次探测恢复）。
     */
    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(name = "redisState", fallbackMethod = "writeStateFallback")
    void writeStateWithBreaker(TelemetryReportRequest req) {
        String key = DeviceInstanceService.STATE_KEY_PREFIX + req.getSn();
        stringRedisTemplate.opsForHash().put(key, req.getMetric(), req.getValue().toPlainString());
        stringRedisTemplate.expire(key, Duration.ofSeconds(stateTtlSeconds));
    }

    /**
     * 断路器 fallback：Redis 异常时静默降级（返回值无意义，仅承接签名）。
     */
    void writeStateFallback(TelemetryReportRequest req, Throwable t) {
        log.debug("redis state write fallback, sn={}, cause={}", req.getSn(), t.getMessage());
    }
}
