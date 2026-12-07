package com.energy.device.service;

import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.spi.DeviceKeyVerifier;
import com.energy.device.dto.TelemetryReportRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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

    private static final Set<String> STATE_METRICS = Set.of("soc", "activePower", "temperature");
    private static final BigDecimal NUMERIC_OVERFLOW_THRESHOLD = new BigDecimal("99999999999999.99995");
    private static final long EXTERNAL_REPORT_WINDOW_MS = 600_000L;
    private static final int YIELD_BATCH_SIZE = 1_000;
    private static final int MAX_PENDING_YIELDS = 20_000;

    private final TelemetryBuffer telemetryBuffer;
    private final DeviceStateWriter deviceStateWriter;
    private final DeviceKeyVerifier deviceKeyVerifier;
    private final BusinessMetrics metrics;
    private final StringRedisTemplate yieldRedis;

    private final ConcurrentHashMap<String, Long> externalLastReport = new ConcurrentHashMap<>();
    private final LinkedHashSet<String> pendingYields = new LinkedHashSet<>();

    @Value("${energy.cluster.enabled:false}")
    private boolean clusterEnabled;

    /** Redis 状态缓存 TTL（秒） */
    @Value("${energy.redis-state-ttl-seconds:5}")
    private long stateTtlSeconds;

    /**
     * 接收一帧遥测（MQTT 路径）：EMQX HTTP 认证已完成设备身份，无需再验 Key。
     *
     * @param req 上报请求
     */
    public void report(TelemetryReportRequest req) {
        doReport(req, "mqtt", false);
    }

    /** MQTT/Kafka 保留被拒帧并重投，过载尝试不计为实际丢失。 */
    public void reportFromBroker(TelemetryReportRequest req, String source) {
        doReport(req, source, true);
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
            throw new BusinessException(401, "遥测上报需有效的设备 API-Key");
        }
        doReport(req, "http", false);
    }

    /**
     * 模拟器专用上报入口（dev 遥测合成数据源）：与真实设备通道区分标记，
     * 供 {@link #recentlyExternallyReported} 判定模拟器是否应让位真实设备。
     */
    public void reportFromSimulator(TelemetryReportRequest req) {
        doReport(req, "simulator", false);
    }

    /** 返回让位窗口内的设备。Redis 批量查询失败时保留本机已知结果。 */
    public Set<String> recentlyExternallyReported(Collection<String> serials) {
        long cutoff = System.currentTimeMillis() - EXTERNAL_REPORT_WINDOW_MS;
        Set<String> reported = new HashSet<>();
        List<String> remote = new ArrayList<>();
        for (String sn : serials) {
            if (externalLastReport.getOrDefault(sn, 0L) > cutoff) {
                reported.add(sn);
            } else if (clusterEnabled) {
                remote.add(sn);
            }
        }
        try {
            for (int from = 0; from < remote.size(); from += YIELD_BATCH_SIZE) {
                List<String> batch = remote.subList(from, Math.min(from + YIELD_BATCH_SIZE, remote.size()));
                List<String> markers = yieldRedis.opsForValue().multiGet(batch.stream().map(TelemetryService::yieldKey).toList());
                if (markers != null) {
                    for (int i = 0; i < markers.size(); i++) {
                        if (markers.get(i) != null) {
                            reported.add(batch.get(i));
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            log.debug("event=simulator.yield.read.failed cause={}", e.getClass().getSimpleName());
        }
        return reported;
    }

    private static String yieldKey(String sn) {
        return "sim:yield:" + sn;
    }

    private void markYield(String sn) {
        externalLastReport.merge(sn, System.currentTimeMillis(), Math::max);
        if (clusterEnabled) {
            synchronized (pendingYields) {
                if (pendingYields.add(sn) && pendingYields.size() > MAX_PENDING_YIELDS) {
                    pendingYields.removeFirst();
                }
            }
        }
    }

    @Scheduled(fixedDelay = 60_000L)
    void pruneYieldHistory() {
        long cutoff = System.currentTimeMillis() - EXTERNAL_REPORT_WINDOW_MS;
        externalLastReport.entrySet().removeIf(entry -> entry.getValue() <= cutoff);
    }

    /** 在调度线程合并同一设备的上报，每批一次 Redis pipeline。 */
    @Scheduled(fixedDelay = 1_000L)
    void flushYieldMarkers() {
        List<String> batch;
        synchronized (pendingYields) {
            if (pendingYields.isEmpty()) {
                return;
            }
            batch = new ArrayList<>(Math.min(YIELD_BATCH_SIZE, pendingYields.size()));
            while (batch.size() < YIELD_BATCH_SIZE && !pendingYields.isEmpty()) {
                batch.add(pendingYields.removeFirst());
            }
        }
        try {
            yieldRedis.executePipelined((RedisCallback<Object>) connection -> {
                for (String sn : batch) {
                    long remaining = externalLastReport.getOrDefault(sn, 0L)
                            + EXTERNAL_REPORT_WINDOW_MS - System.currentTimeMillis();
                    if (remaining > 0) {
                        connection.stringCommands().pSetEx(yieldRedis.getStringSerializer().serialize(yieldKey(sn)),
                                remaining, new byte[]{'1'});
                    }
                }
                return null;
            });
        } catch (RuntimeException e) {
            log.debug("event=simulator.yield.write.failed cause={}", e.getClass().getSimpleName());
        }
    }

    /** 快速路径主体：校验注册入批量缓冲 + 白名单指标进 Redis 实时状态缓存 */
    private void doReport(TelemetryReportRequest req, String source, boolean brokerRetainsFrame) {
        // DTO 级校验（P1）：MQTT/Kafka 路径程序化构造 DTO 绕过 HTTP @Valid，
        // 超长 metric / 超宽 value 直插入队会让 batchUpdate 抛 SQLException →
        // 整批好帧回灌队尾反复炸批，队列只进不出直至打满开始丢帧（毒帧冻结管道）。
        // HTTP 路径已过 @Valid，此处二次校验幂等无感。
        validateFrame(req);
        // 校验注册并入批量缓冲；区分"未注册"（404）与"队列满丢弃"（507，触发上游重发）。
        // Phase 1 诚实化：不再对丢弃返回成功——见十维度走查报告维度 1。
        TelemetryBuffer.OfferResult offered = brokerRetainsFrame
                ? telemetryBuffer.offerWithStatus(req, false) : telemetryBuffer.offerWithStatus(req);
        if (offered == TelemetryBuffer.OfferResult.UNKNOWN_DEVICE) {
            throw new BusinessException(404, "设备未注册: " + req.getSn());
        }
        if (offered == TelemetryBuffer.OfferResult.DROPPED_QUEUE_FULL) {
            if ("simulator".equals(source)) {
                // 模拟器是内存数据源，丢弃不影响正确性（下一拍重算即可），吞掉避免中断演示
                log.debug("event=simulator.telemetry.dropped sn={} metric={}", req.getSn(), req.getMetric());
                return;
            }
            throw new BusinessException(507, "遥测缓冲已满，本帧未持久化，请重发: " + req.getSn());
        }
        if (!"simulator".equals(source)) {
            markYield(req.getSn());
        }
        metrics.telemetryReceived(source);

        // 白名单指标写入 Redis 状态缓存（M4.3 熔断降级：Redis 故障只丢实时状态缓存，
        // 遥测落库主链路不受影响，断路器半开自动探测恢复）
        if (STATE_METRICS.contains(req.getMetric())) {
            try {
                deviceStateWriter.writeState(req.getSn(), req.getMetric(),
                        req.getValue().toPlainString(), stateTtlSeconds);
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
        // PostgreSQL rounds ties away from zero before checking NUMERIC(18,4) precision.
        if (value == null || value.abs().compareTo(NUMERIC_OVERFLOW_THRESHOLD) >= 0) {
            throw new com.energy.common.exception.BusinessException(400,
                    "遥测 value 在舍入后超出 NUMERIC(18,4) 范围");
        }
    }

}
