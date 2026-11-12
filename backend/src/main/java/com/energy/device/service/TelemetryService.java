package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.observability.BusinessMetrics;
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
    private final com.energy.common.spi.DeviceKeyVerifier deviceKeyVerifier;
    private final BusinessMetrics metrics;

    /** 需要进入实时状态缓存的指标白名单 */
    private static final Set<String> STATE_METRICS = Set.of("soc", "activePower", "temperature");

    /**
     * 最近被<b>非模拟器</b>通道（MQTT 设备/HTTP API-Key）上报过的 SN → 最近时刻。
     * 模拟器据此让位真实设备（见 {@link #recentlyExternallyReported}）。
     */
    private final java.util.concurrent.ConcurrentHashMap<String, java.time.Instant> externalLastReport =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Redis 状态缓存 TTL（秒） */
    @org.springframework.beans.factory.annotation.Value("${energy.redis-state-ttl-seconds:5}")
    private long stateTtlSeconds;

    /**
     * 接收一帧遥测（MQTT 路径）：EMQX HTTP 认证已完成设备身份，无需再验 Key。
     *
     * @param req 上报请求
     */
    public void report(TelemetryReportRequest req) {
        doReport(req, "mqtt");
    }

    /**
     * 接收一帧遥测（HTTP 直连路径）：必须持有效设备 API-Key 且归属上报 SN，
     * 用户登录 token 不再是遥测写入口（复审 P1-3：防伪造遥测毒化计费输入）。
     *
     * @param req      上报请求
     * @param plainKey 设备明文密钥（HTTP 路径必传）
     */
    public void report(TelemetryReportRequest req, String plainKey) {
        if (plainKey == null || !deviceKeyVerifier.verifyForSn(plainKey, req.getSn())) {
            throw new com.energy.common.exception.BusinessException(401, "遥测上报需有效的设备 API-Key");
        }
        externalLastReport.put(req.getSn(), java.time.Instant.now());
        doReport(req, "http");
    }

    /**
     * 模拟器专用上报入口（dev 遥测合成数据源）：与真实设备通道区分标记，
     * 供 {@link #recentlyExternallyReported} 判定模拟器是否应让位真实设备。
     */
    public void reportFromSimulator(TelemetryReportRequest req) {
        doReport(req, "simulator");
    }

    /** 让位窗口（秒）：真实上报停止该时长后模拟器恢复（同 simulate() 的恢复节奏）。 */
    private static final long EXTERNAL_REPORT_WINDOW_SECONDS = 600;

    /**
     * 该 SN 最近 10 分钟内是否被真实设备通道（MQTT/API-Key）上报过——
     * 模拟器对这类桩停止合成上报，避免两路数据源对同一累计量写不同基线
     * （0→1 走查 R65 实测：模拟器 idle=0 与 API-Key 的充电读数交错，
     * charge_session 电量差分被污染）。
     *
     * <p>顺带做过期淘汰：模拟器每 30 秒对全量 SN 调本方法，10 分钟前的陈旧
     * entry（设备已删除/已停报）在此时清理——map 不随设备删除残留（R92 走查）。</p>
     */
    public boolean recentlyExternallyReported(String sn) {
        java.time.Instant cutoff = java.time.Instant.now().minusSeconds(EXTERNAL_REPORT_WINDOW_SECONDS);
        if (externalLastReport.size() > 64) {
            externalLastReport.values().removeIf(t -> t.isBefore(cutoff));
        }
        java.time.Instant t = externalLastReport.get(sn);
        return t != null && t.isAfter(cutoff);
    }

    /** 快速路径主体：校验注册入批量缓冲 + 白名单指标进 Redis 实时状态缓存 */
    private void doReport(TelemetryReportRequest req, String source) {
        // 真实设备通道（mqtt/http）记录最近上报时刻，供模拟器让位判定（simulator 通道不计）
        if (!"simulator".equals(source)) {
            externalLastReport.put(req.getSn(), java.time.Instant.now());
        }
        // DTO 级校验（P1）：MQTT/Kafka 路径程序化构造 DTO 绕过 HTTP @Valid，
        // 超长 metric / 超宽 value 直插入队会让 batchUpdate 抛 SQLException →
        // 整批好帧回灌队尾反复炸批，队列只进不出直至打满开始丢帧（毒帧冻结管道）。
        // HTTP 路径已过 @Valid，此处二次校验幂等无感。
        validateFrame(req);
        // 校验注册并入批量缓冲（未知 SN 直接拒绝）
        if (!telemetryBuffer.offer(req)) {
            throw new com.energy.common.exception.BusinessException(404, "设备未注册: " + req.getSn());
        }
        metrics.telemetryReceived(source);

        // 白名单指标写入 Redis 状态缓存（M4.3 熔断降级：Redis 故障只丢实时状态缓存，
        // 遥测落库主链路不受影响，断路器半开自动探测恢复）
        if (STATE_METRICS.contains(req.getMetric())) {
            try {
                writeStateWithBreaker(req);
            } catch (io.github.resilience4j.circuitbreaker.CallNotPermittedException e) {
                // 断路器 OPEN：直接跳过，不打日志洪水（每窗口只记录一次的状态由 micrometer 承担）
                metrics.redisStateDegraded("circuit-open");
            } catch (Exception e) {
                // Redis 其他异常：吞掉但不装看不见——低频记录，主链路继续
                metrics.redisStateDegraded("redis-error");
                log.debug("redis state write degraded, sn={} metric={}", req.getSn(), req.getMetric());
            }
        }
    }

    /**
     * 帧级校验（schema 边界）：sn/metric 长度与字符集、value 整数位宽（device_telemetry
     * 为 NUMERIC(18,4)，整数位 >14 的值 INSERT 即 SQLException）。
     *
     * @param req 上报帧
     */
    private static void validateFrame(TelemetryReportRequest req) {
        String sn = req.getSn();
        String metric = req.getMetric();
        java.math.BigDecimal value = req.getValue();
        if (sn == null || sn.isBlank() || sn.length() > 64) {
            throw new com.energy.common.exception.BusinessException(400, "遥测 sn 非法（空或超 64 字符）");
        }
        if (metric == null || metric.isBlank() || metric.length() > 64 || !metric.matches("[A-Za-z0-9_.]+")) {
            throw new com.energy.common.exception.BusinessException(400, "遥测 metric 非法: " + metric);
        }
        if (value == null || value.abs().toBigInteger().toString().length() > 14) {
            throw new com.energy.common.exception.BusinessException(400,
                    "遥测 value 超出 NUMERIC(18,4) 整数位宽: " + value);
        }
    }

    /**
     * 状态写经 redisState 断路器（failureRate>50% 开闸 10s，半开 3 次探测恢复）。
     *
     * <p>put+expire 非原子：expire 失败（连接断/进程异常）会留下永不过期的脏状态 key，
     * 实时面板从此永远读到陈旧值——expire 失败即删除补偿，宁可丢实时缓存也不留脏数据。</p>
     */
    @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(name = "redisState", fallbackMethod = "writeStateFallback")
    void writeStateWithBreaker(TelemetryReportRequest req) {
        String key = DeviceInstanceService.STATE_KEY_PREFIX + req.getSn();
        stringRedisTemplate.opsForHash().put(key, req.getMetric(), req.getValue().toPlainString());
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
    void writeStateFallback(TelemetryReportRequest req, Throwable t) {
        log.debug("redis state write fallback, sn={}, cause={}", req.getSn(), t.getMessage());
    }
}
