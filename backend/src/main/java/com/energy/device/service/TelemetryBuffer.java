package com.energy.device.service;

import com.energy.alert.engine.ChainAlertEvaluator;
import com.energy.alert.engine.TelemetryEvent;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import org.springframework.context.event.EventListener;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 遥测批量落库缓冲：上报线程只入队，定时批量写时序表 + 刷心跳 + 触发告警链。
 *
 * <p>为什么：高频遥测逐条同步写库（1 SELECT + 1 UPDATE + 1 INSERT/帧）会把
 * MQTT/HTTP 入站线程拖死；改为有界队列 + 批量 INSERT 后，单帧成本摊薄为
 * 一次 batchUpdate。队列满时拒绝新帧（不淘汰已确认入队的帧）并计数、记 telemetry_drop_log，
 * HTTP 调用方回 507；代理入口保留帧并重试入队。</p>
 *
 * <p>SN 缓存：设备注册信息极少变化，5 分钟 TTL 消除每帧 selectOne；
 * 未知 SN 短负缓存 30 秒，防止未注册设备刷库。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelemetryBuffer {

    private final DeviceInstanceMapper deviceInstanceMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ChainAlertEvaluator chainAlertEvaluator;
    private final TransactionTemplate transactionTemplate;
    private final BusinessMetrics metrics;
    private final com.energy.common.realtime.RealtimePushService realtimePushService;
    private final ClusterSignals clusterSignals;

    /** 队列容量 */
    @Value("${energy.telemetry.buffer-capacity:20000}")
    private int bufferCapacity;

    /** 冲刷周期（毫秒）：自管单线程调度器的 fixedDelay */
    @Value("${energy.telemetry.flush-interval-ms:500}")
    private long flushIntervalMs;

    /** 每批最大条数 */
    @Value("${energy.telemetry.flush-batch:500}")
    private int flushBatch;

    /** 单轮冲刷最多批数（复审 PF-01）：8×500=4000 帧/500ms=8000 帧/s 应用层吞吐，
     * 队列清空即止——原单批 500 使应用层吞吐封顶 1000 帧/s（约 5000 设备即触顶丢计费原始数据） */
    @Value("${energy.telemetry.flush-max-batches:8}")
    private int flushMaxBatches;

    /** 失败批次最多连续尝试轮数（含首轮）：仍失败则按丢弃记账并放行后续帧，避免永久失败批次堵死整条摄入链路 */
    @Value("${energy.telemetry.retry-attempts:3}")
    private int retryAttempts;

    /** 设备注册缓存 TTL（毫秒） */
    private static final long DEVICE_CACHE_TTL_MS = 5 * 60 * 1000L;
    /** 未知 SN 负缓存 TTL（毫秒） */
    private static final long NEGATIVE_CACHE_TTL_MS = 30 * 1000L;
    /** 设备缓存条数上限：超限时主动清理过期项，防止海量伪造 SN 撑爆堆 */
    private static final int DEVICE_CACHE_MAX = 10_000;
    /** 同 SN 心跳落库最小间隔：遥测高频帧不需要每帧刷 last_heartbeat */
    private static final long HEARTBEAT_THROTTLE_MS = 10_000L;

    private BlockingQueue<TelemetryReportRequest> queue;
    // 失败批次留在队列外，下一轮优先重试。仅在 flush 的监视器内读写。
    private List<TelemetryReportRequest> retryBatch;
    private int retryFailures;

    /** SN → 设备缓存（value 为 null 表示负缓存命中） */
    private final Map<String, CachedDevice> deviceCache = new ConcurrentHashMap<>();
    private final CacheGeneration deviceGeneration = new CacheGeneration();
    private long lastDeviceCachePurgeAt;

    /** SN → 上次心跳落库时间（毫秒），节流用 */
    private final Map<String, Long> lastHeartbeatWrite = new ConcurrentHashMap<>();

    /** 测试观察口（复核 R03b 回归用）：节流表只读视图，生产代码不得依赖 */
    Map<String, Long> lastHeartbeatWriteForTest() {
        return java.util.Collections.unmodifiableMap(lastHeartbeatWrite);
    }

    /** 丢弃计数（观测用；多入站线程并发，volatile++ 非原子会低估并漏发抽样日志） */
    private final java.util.concurrent.atomic.AtomicLong droppedCount = new java.util.concurrent.atomic.AtomicLong(0);

    /**
     * 丢弃帧按 SN 聚合（Phase 1.3）：flush 时解析 SN→siteId 批量 UPSERT 到 telemetry_drop_log。
     * 用 ConcurrentHashMap.merge 保证并发累加；flush 时原子交换取走，避免重复落库。
     */
    private final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong> pendingDrops =
            new ConcurrentHashMap<>();

    /** 遥测冲刷专用调度器（单线程，与 spring.task.scheduling 共享池隔离） */
    private ScheduledExecutorService flushScheduler;

    /** 缓存的设备信息（不可变快照） */
    private record CachedDevice(Long id, Long siteId, Long tenantId, String sn, long cachedAt) {
    }

    /**
     * 初始化有界队列（字段注入后才能读 bufferCapacity）并启动冲刷调度器。
     *
     * <p>冲刷不走 Spring 共享调度线程池：该池（spring.task.scheduling.pool.size）
     * 同时跑账单/评估等分钟级任务，长任务窗口内 fixedDelay 冲刷被整体推迟，
     * 队列在此期间溢出丢的是计费原始数据。此处单线程自管，仅受本任务自身耗时影响。</p>
     */
    @PostConstruct
    void initQueueAndScheduler() {
        queue = new ArrayBlockingQueue<>(bufferCapacity);
        flushScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "telemetry-flush");
            t.setDaemon(true);
            return t;
        });
        flushScheduler.scheduleWithFixedDelay(this::flushQuietly, flushIntervalMs, flushIntervalMs,
                TimeUnit.MILLISECONDS);
    }

    /** 入队结果（Phase 1 诚实化：区分"未注册"与"队列满丢弃"，后者必须让上游感知）。 */
    public enum OfferResult {
        /** 已入队，等待批量落库 */
        ACCEPTED,
        /** 设备未注册（负缓存命中），永久拒绝——调用方按 404 处理 */
        UNKNOWN_DEVICE,
        /** 队列满导致该帧被丢弃，未持久化——调用方按 507 处理并触发上游重发 */
        DROPPED_QUEUE_FULL
    }

    /**
     * 入队一帧遥测；队列满时本帧被拒绝（不淘汰已入队的帧）。
     *
     * <p>保留 boolean 签名以兼容既有调用与测试：true=已入队；false=设备未注册或队列满。
     * 新代码应改用 {@link #offerWithStatus} 以区分"队列满拒绝"——见 Phase 1 诚实化。</p>
     *
     * @param req 遥测帧
     * @return true=已入队；false=设备未注册（负缓存命中，直接拒绝）或队列满被拒
     */
    public boolean offer(TelemetryReportRequest req) {
        return offerWithStatus(req) == OfferResult.ACCEPTED;
    }

    /**
     * 入队并返回三态结果。队列满时返回 {@link OfferResult#DROPPED_QUEUE_FULL}，
     * 不再对上游隐瞒"帧未持久化"的事实（原实现无条件 return true，HTTP 回 200，
     * 设备/模拟器误以为上报成功——见十维度走查报告维度 1）。
     *
     * <p>过载语义：拒绝的是当前新帧，已入队的帧一律保留。被拒帧的 HTTP 上报拿到 507 后重发，
     * 重发帧靠 {@code uk_telemetry_frame} 幂等；而已入队帧对应的 HTTP 响应早已是 200，
     * 设备不会重发，淘汰它等于静默丢失计费原始数据。</p>
     *
     * @param req 遥测帧
     * @return 入队结果
     */
    public OfferResult offerWithStatus(TelemetryReportRequest req) {
        return offerWithStatus(req, true);
    }

    /** 持有原帧等待重投的入口只感知队列满，避免把待重试的帧记成丢失。 */
    OfferResult offerWithStatus(TelemetryReportRequest req, boolean recordRejection) {
        if (resolveDevice(req.getSn()).id() == null) {
            return OfferResult.UNKNOWN_DEVICE;
        }
        if (queue.offer(req)) {
            return OfferResult.ACCEPTED;
        }
        if (!recordRejection) {
            return OfferResult.DROPPED_QUEUE_FULL;
        }
        // 队列满：拒绝本帧并如实上报（507）。不淘汰队首——队首帧对应的响应已经确认成功，
        // 上游不会重发，淘汰即静默丢帧。
        metrics.telemetryDropped();
        recordDrop(req.getSn());
        if (droppedCount.incrementAndGet() % 100 == 1) {
            log.warn("telemetry buffer full, rejected frames total={}", droppedCount.get());
        }
        return OfferResult.DROPPED_QUEUE_FULL;
    }

    /** 累计丢弃帧数（供封账完整性与运行诊断读取；计数为只增）。 */
    public long droppedFrames() {
        return droppedCount.get();
    }

    /** 登记一帧丢弃（按 SN 聚合，flush 时落 telemetry_drop_log）。 */
    private void recordDrop(String sn) {
        if (sn == null) {
            return;
        }
        pendingDrops.computeIfAbsent(sn, k -> new java.util.concurrent.atomic.AtomicLong(0))
                .incrementAndGet();
    }

    /**
     * 把聚合的丢弃帧按站点+当日 UPSERT 到 telemetry_drop_log（Phase 1.3）。
     * 在 flush 末尾调用；单次失败只记日志、不清空待写项（下轮重试），
     * 但为避免无界增长，成功写出的 SN 从 map 移除。
     */
    private void persistDrops(LocalDateTime now) {
        if (pendingDrops.isEmpty()) {
            return;
        }
        java.util.List<java.util.Map.Entry<String, Long>> snapshot = new ArrayList<>();
        for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e : pendingDrops.entrySet()) {
            snapshot.add(java.util.Map.entry(e.getKey(), e.getValue().get()));
        }
        java.time.LocalDate dropDate = now.toLocalDate();
        int written = 0;
        for (var entry : snapshot) {
            CachedDevice dev = resolveDevice(entry.getKey());
            if (dev.siteId() == null) {
                // 未知设备的丢弃无法归属站点；清除该键防止伪造 SN 撑爆 map
                pendingDrops.remove(entry.getKey());
                continue;
            }
            try {
                jdbcTemplate.update(
                        "INSERT INTO telemetry_drop_log(site_id, drop_date, dropped, updated_at) "
                                + "VALUES (?, ?, ?, now()) "
                                + "ON CONFLICT (site_id, drop_date) DO UPDATE "
                                + "SET dropped = telemetry_drop_log.dropped + EXCLUDED.dropped, "
                                + "updated_at = now()",
                        dev.siteId(), java.sql.Date.valueOf(dropDate), entry.getValue());
                // 只扣减本次已写入的快照值，保留写入期间并发累加的新丢弃（不能直接 remove）。
                pendingDrops.computeIfPresent(entry.getKey(), (k, counter) -> {
                    long left = counter.get() - entry.getValue();
                    return left <= 0 ? null : new java.util.concurrent.atomic.AtomicLong(left);
                });
                written++;
            } catch (Exception e) {
                log.warn("telemetry drop log persist failed, sn={} will retry: {}", entry.getKey(), e.toString());
            }
        }
        if (written > 0) {
            log.warn("event=telemetry.drop.persisted site-drops written={} sn-keys={}", written, snapshot.size());
        }
    }

    /**
     * 冲刷一轮：把队列内容批量落库（由 {@link #flushScheduler} 按 fixedDelay 触发）。
     */
    public synchronized void flush() {
        // 复审 PF-01：单轮抽干至多 flushMaxBatches 批，队列清空即止——
        // 原单批实现把应用层吞吐封顶在 flushBatch/flushInterval（1000 帧/s），
        // 高峰期队列 20000 帧仅约 20s 缓冲即开始丢计费原始数据
        for (int round = 0; round < Math.max(1, flushMaxBatches); round++) {
            List<TelemetryReportRequest> batch = retryBatch;
            if (batch == null) {
                batch = new ArrayList<>(flushBatch);
                queue.drainTo(batch, flushBatch);
            }
            metrics.setBufferUsage(queue.size());
            if (batch.isEmpty()) {
                break; // 无遥测帧可冲刷，但下方 persistDrops 仍需执行（丢弃事件可能已聚合）
            }
            long started = System.nanoTime();
            try {
                persistBatch(batch);
                retryBatch = null;
                retryFailures = 0;
            } catch (Exception e) {
                metrics.telemetryFlushFailed();
                log.error("telemetry batch persist failed, attempt {}/{} for {} frames",
                        retryFailures + 1, Math.max(1, retryAttempts), batch.size(), e);
                if (retryBatch == null) {
                    // 首次失败：整批留队外优先重试，不回灌队尾——保序优先于吞吐。
                    retryBatch = batch;
                    retryFailures = 1;
                    return;
                }
                // 已有失败批次在重试：本轮拉到的是新帧。把新帧回灌队尾后立刻让位，
                // 让重试批次继续轮转，而不是无限期占死队首停掉后续帧和丢弃日志。
                if (batch != retryBatch) {
                    for (TelemetryReportRequest req : batch) {
                        if (!queue.offer(req)) {
                            metrics.telemetryDropped();
                            recordDrop(req.getSn());
                            droppedCount.incrementAndGet();
                        }
                    }
                }
                retryFailures++;
                if (retryFailures >= Math.max(1, retryAttempts)) {
                    // 连续多轮重试仍失败：按丢弃记账（计数 + telemetry_drop_log），
                    // 运维已有 flush.failed 指标与 ERROR 日志可告警；放行后续帧。
                    dropRetryBatch(retryBatch);
                    retryBatch = null;
                    retryFailures = 0;
                }
                return;
            }
            metrics.telemetryFlushed(batch.size(), System.nanoTime() - started);
            notifyRealtimeTick(batch.size());
        }
        // 每轮冲刷都尝试把聚合的丢弃事件落库（Phase 1.3，持久化供封账守卫读取）
        persistDrops(LocalDateTime.now());
    }

    private void dropRetryBatch(List<TelemetryReportRequest> batch) {
        if (batch == null) {
            return;
        }
        for (TelemetryReportRequest req : batch) {
            metrics.telemetryDropped();
            recordDrop(req.getSn());
            droppedCount.incrementAndGet();
        }
        log.error("telemetry retry batch exhausted after {} attempts, dropped {} frames and recorded drop log",
                retryAttempts, batch.size());
    }

    /**
     * 调度器入口：单次冲刷异常不能抛出——{@code scheduleWithFixedDelay} 的任务一旦抛出
     * 未捕获异常即停止重排，冲刷线程静默死亡，队列随后溢出丢帧。
     */
    private void flushQuietly() {
        try {
            flush();
        } catch (Exception e) {
            metrics.telemetryFlushFailed();
            log.error("telemetry flush round aborted, will retry next round", e);
        }
    }

    /**
     * 批量落库：INSERT 时序 + 合并刷心跳（节流） + 逐帧告警评估。
     * DB 写入包在短事务里：时序与心跳要么都进要么都不进（计费 importKwh 依赖此表）。
     *
     * @param batch 遥测帧列表（保序）
     */
    private void persistBatch(List<TelemetryReportRequest> batch) {
        LocalDateTime now = LocalDateTime.now();
        // 心跳合并：同 SN 多帧只刷一次 + 10s 节流（高频帧场景下 last_heartbeat 无需逐批更新）。
        // 节流状态在事务提交后才推进（复核 R03）：此前在事务内推进，DB 写入回滚后
        // 节流已生效，下一轮成功重试反而被 10s 窗口压住不刷心跳
        Map<String, LocalDateTime> heartbeats = new LinkedHashMap<>();
        transactionTemplate.executeWithoutResult(tx -> {
            // Phase 1 幂等（V86 唯一索引 uk_telemetry_frame）：重发帧命中完全相同的
            // (device_sn, metric, time, value) 时直接跳过，避免 507 重试导致金额双倍计费。
            // 含 value 是因为同刻同指标允许多条不同读数（如峰段追加充电，见 RevenueReconciliationIT）。
            jdbcTemplate.batchUpdate(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?) "
                            + "ON CONFLICT (device_sn, metric, time, value) DO NOTHING",
                    batch, batch.size(), (ps, req) -> {
                        // 优先设备侧时间戳（断网补传的帧不能写成冲刷时刻）
                        ps.setTimestamp(1, Timestamp.valueOf(parseFrameTime(req.getTs(), now)));
                        ps.setString(2, req.getSn());
                        ps.setString(3, req.getMetric());
                        ps.setBigDecimal(4, req.getValue());
                    });
            for (TelemetryReportRequest req : batch) {
                Long last = lastHeartbeatWrite.get(req.getSn());
                if (last != null && System.currentTimeMillis() - last < HEARTBEAT_THROTTLE_MS) {
                    continue;
                }
                heartbeats.putIfAbsent(req.getSn(), now);
            }
            if (!heartbeats.isEmpty()) {
                // deleted = 0：已逻辑删除/报废设备的心跳不再复活为 online（生命周期终态不被覆盖）
                jdbcTemplate.batchUpdate(
                        "UPDATE device_instance SET last_heartbeat = ?, status = 'online' WHERE sn = ? AND deleted = 0",
                        new ArrayList<>(heartbeats.entrySet()), heartbeats.size(), (ps, e) -> {
                            ps.setTimestamp(1, Timestamp.valueOf(e.getValue()));
                            ps.setString(2, e.getKey());
                        });
            }
        });
        // 提交成功才推进节流：回滚不推进，重试下一轮仍会刷心跳
        long committedAt = System.currentTimeMillis();
        for (String sn : heartbeats.keySet()) {
            lastHeartbeatWrite.put(sn, committedAt);
        }

        // 告警评估：失败不影响落库（链内部已捕获，此处兜底防单帧异常中断整批后续处理）。
        // 按批计时而非逐帧 Observation：评估是逐帧热路径，逐帧 span/长任务计时器在万站规模下开销与导出量过大
        long evalStarted = System.nanoTime();
        for (TelemetryReportRequest req : batch) {
            try {
                CachedDevice dev = resolveDevice(req.getSn());
                if (dev.id() == null) {
                    continue;
                }
                chainAlertEvaluator.evaluate(new TelemetryEvent(
                        dev.siteId(), dev.id(), req.getMetric(), req.getValue(), dev.tenantId()));
            } catch (Exception e) {
                log.error("alert evaluate failed in flush, sn={}, metric={}", req.getSn(), req.getMetric(), e);
            }
        }
        metrics.alertEvaluatedBatch(System.nanoTime() - evalStarted);
    }

    /** 遥测冲刷后发 SSE 刷新信号（telemetry.tick）：只含帧数不含数据，节流到 ≥1s 一次 */
    private void notifyRealtimeTick(int frames) {
        long now = System.currentTimeMillis();
        if (now - lastTickAt < TICK_THROTTLE_MS) {
            return;
        }
        lastTickAt = now;
        realtimePushService.telemetryTick(frames);
        clusterSignals.publishTelemetryTick(frames);
    }

    private static final long TICK_THROTTLE_MS = 1000L;

    private volatile long lastTickAt = 0L;

    /**
     * 解析设备侧时间戳：兼容 ISO（yyyy-MM-ddTHH:mm:ss）与空格分隔两种格式；
     * 非法或缺省回退为服务端接收时间。
     *
     * @param ts   设备侧时间字符串（可空）
     * @param fallback 回退时间
     * @return 帧时间
     */
    private static LocalDateTime parseFrameTime(String ts, LocalDateTime fallback) {
        if (ts == null || ts.isBlank()) {
            return fallback;
        }
        try {
            LocalDateTime t = ts.contains("T")
                    ? LocalDateTime.parse(ts)
                    : LocalDateTime.parse(ts, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            // 设备时钟漂移防护：可解析但离谱的 ts（9999 年/1990 年）会污染超表桶与账期窗口，
            // 钳制到 [2000-01-01, 冲刷时刻+1天] 区间外回退 fallback
            if (t.isBefore(LocalDateTime.of(2000, 1, 1, 0, 0)) || t.isAfter(fallback.plusDays(1))) {
                return fallback;
            }
            return t;
        } catch (Exception e) {
            return fallback;
        }
    }

    /** 解析设备。未知 SN 也缓存；这类快照的 id 为空。 */
    private CachedDevice resolveDevice(String sn) {
        long now = System.currentTimeMillis();
        CachedDevice cached = deviceCache.get(sn);
        if (cached != null && now - cached.cachedAt() < (cached.id() == null ? NEGATIVE_CACHE_TTL_MS : DEVICE_CACHE_TTL_MS)) {
            return cached;
        }
        long snapshot = deviceGeneration.snapshot();
        DeviceInstance device = deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn));
        CachedDevice fresh = device == null
                ? new CachedDevice(null, null, null, sn, now)
                : new CachedDevice(device.getId(), device.getSiteId(), device.getTenantId(), sn, now);
        deviceGeneration.storeIfCurrent(snapshot, () -> {
            if (deviceCache.size() >= DEVICE_CACHE_MAX && now - lastDeviceCachePurgeAt >= 1_000L) {
                purgeExpiredCache(now);
                lastDeviceCachePurgeAt = now;
            }
            if (deviceCache.size() < DEVICE_CACHE_MAX || deviceCache.containsKey(sn)) {
                deviceCache.put(sn, fresh);
            }
        });
        return fresh;
    }

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.DEVICE) {
            deviceGeneration.evict(() -> {
                deviceCache.remove(eviction.key());
                lastHeartbeatWrite.remove(eviction.key());
            });
        }
    }

    /**
     * 清理过期缓存项（注册 5 分钟 / 未知 SN 30 秒）与对应心跳节流记录，
     * 防止海量伪造 SN 把缓存撑爆。
     */
    private void purgeExpiredCache(long now) {
        Iterator<Map.Entry<String, CachedDevice>> it = deviceCache.entrySet().iterator();
        while (it.hasNext()) {
            CachedDevice c = it.next().getValue();
            long ttl = c.id() == null ? NEGATIVE_CACHE_TTL_MS : DEVICE_CACHE_TTL_MS;
            if (now - c.cachedAt() >= ttl) {
                it.remove();
                lastHeartbeatWrite.remove(c.sn());
            }
        }
    }

    /**
     * 停机前冲刷残余，避免丢最后一批。
     */
    @PreDestroy
    void flushOnShutdown() throws InterruptedException {
        if (flushScheduler != null) {
            flushScheduler.shutdown();
            if (!flushScheduler.awaitTermination(2, TimeUnit.SECONDS)) {
                flushScheduler.shutdownNow();
            }
        }
        // 调度器已停，停机窗口内继续冲刷队列和待重试批次。
        long deadline = System.currentTimeMillis() + 2000L;
        while (hasPendingFrames() && System.currentTimeMillis() < deadline) {
            flushQuietly();
        }
    }

    private synchronized boolean hasPendingFrames() {
        return retryBatch != null || !queue.isEmpty();
    }
}
