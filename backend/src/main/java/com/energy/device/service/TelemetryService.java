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

        // 白名单指标写入 Redis 状态缓存
        if (STATE_METRICS.contains(req.getMetric())) {
            String key = DeviceInstanceService.STATE_KEY_PREFIX + req.getSn();
            stringRedisTemplate.opsForHash().put(key, req.getMetric(), req.getValue().toPlainString());
            stringRedisTemplate.expire(key, Duration.ofSeconds(stateTtlSeconds));
        }
    }
}
