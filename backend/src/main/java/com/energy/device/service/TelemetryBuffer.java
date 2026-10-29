package com.energy.device.service;

import com.energy.alert.engine.ChainAlertEvaluator;
import com.energy.alert.engine.TelemetryEvent;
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
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 遥测批量落库缓冲：上报线程只入队，定时批量写时序表 + 刷心跳 + 触发告警链。
 *
 * <p>为什么：高频遥测逐条同步写库（1 SELECT + 1 UPDATE + 1 INSERT/帧）会把
 * MQTT/HTTP 入站线程拖死；改为有界队列 + 批量 INSERT 后，单帧成本摊薄为
 * 一次 batchUpdate。遥测属可容忍少量丢失的数据（QoS0 语义），队列满丢弃最旧并计数告警日志。</p>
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

    /** 队列容量 */
    @Value("${energy.telemetry.buffer-capacity:20000}")
    private int bufferCapacity;

    /** 每批最大条数 */
    @Value("${energy.telemetry.flush-batch:500}")
    private int flushBatch;

    /** 设备注册缓存 TTL（毫秒） */
    private static final long DEVICE_CACHE_TTL_MS = 5 * 60 * 1000L;
    /** 未知 SN 负缓存 TTL（毫秒） */
    private static final long NEGATIVE_CACHE_TTL_MS = 30 * 1000L;

    private BlockingQueue<TelemetryReportRequest> queue;

    /** SN → 设备缓存（value 为 null 表示负缓存命中） */
    private final Map<String, CachedDevice> deviceCache = new ConcurrentHashMap<>();

    /** 丢弃计数（观测用） */
    private volatile long droppedCount = 0;

    /** 缓存的设备信息（不可变快照） */
    private record CachedDevice(Long id, Long siteId, String sn, long cachedAt) {
    }

    /**
     * 初始化有界队列（字段注入后才能读 bufferCapacity）。
     */
    @PostConstruct
    void initQueue() {
        queue = new ArrayBlockingQueue<>(bufferCapacity);
    }

    /**
     * 入队一帧遥测；队列满丢最旧一帧腾位，新帧必须进队。
     *
     * @param req 遥测帧
     * @return true=已入队；false=设备未注册（负缓存命中，直接拒绝）
     */
    public boolean offer(TelemetryReportRequest req) {
        DeviceInstance device = resolveDevice(req.getSn());
        if (device == null) {
            return false;
        }
        if (!queue.offer(req)) {
            queue.poll();
            droppedCount++;
            if (droppedCount % 100 == 1) {
                log.warn("telemetry buffer full, dropped frames total={}", droppedCount);
            }
            queue.offer(req);
        }
        return true;
    }

    /**
     * 定时冲刷：每 500ms 把队列内容批量落库。
     */
    @Scheduled(fixedDelay = 500)
    public void flush() {
        List<TelemetryReportRequest> batch = new ArrayList<>(flushBatch);
        queue.drainTo(batch, flushBatch);
        if (batch.isEmpty()) {
            return;
        }
        persistBatch(batch);
    }

    /**
     * 批量落库：INSERT 时序 + 合并刷心跳 + 逐帧告警评估。
     *
     * @param batch 遥测帧列表（保序）
     */
    private void persistBatch(List<TelemetryReportRequest> batch) {
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.batchUpdate(
                "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, ?, ?)",
                batch, batch.size(), (ps, req) -> {
                    ps.setTimestamp(1, Timestamp.valueOf(now));
                    ps.setString(2, req.getSn());
                    ps.setString(3, req.getMetric());
                    ps.setBigDecimal(4, req.getValue());
                });

        // 心跳合并：同 SN 多帧只刷一次
        Map<String, LocalDateTime> heartbeats = new LinkedHashMap<>();
        for (TelemetryReportRequest req : batch) {
            heartbeats.putIfAbsent(req.getSn(), now);
        }
        jdbcTemplate.batchUpdate(
                "UPDATE device_instance SET last_heartbeat = ?, status = 'online' WHERE sn = ?",
                new ArrayList<>(heartbeats.entrySet()), heartbeats.size(), (ps, e) -> {
                    ps.setTimestamp(1, Timestamp.valueOf(e.getValue()));
                    ps.setString(2, e.getKey());
                });

        // 告警评估：失败不影响落库（链内部已捕获，此处兜底防单帧异常中断整批后续处理）
        for (TelemetryReportRequest req : batch) {
            try {
                CachedDevice dev = deviceCache.get(req.getSn());
                if (dev == null) {
                    continue;
                }
                chainAlertEvaluator.evaluate(new TelemetryEvent(
                        dev.siteId(), dev.id(), req.getMetric(), req.getValue()));
            } catch (Exception e) {
                log.error("alert evaluate failed in flush, sn={}, metric={}", req.getSn(), req.getMetric(), e);
            }
        }
    }

    /**
     * 解析设备（带缓存）。未知 SN 写入负缓存，避免反复查库。
     *
     * @param sn 设备SN
     * @return 设备；未注册返回 null
     */
    private DeviceInstance resolveDevice(String sn) {
        long now = System.currentTimeMillis();
        CachedDevice cached = deviceCache.get(sn);
        if (cached != null && now - cached.cachedAt() < DEVICE_CACHE_TTL_MS) {
            return cached.id() == null ? null : toInstance(cached);
        }
        DeviceInstance device = deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn));
        if (device == null) {
            deviceCache.put(sn, new CachedDevice(null, null, sn, now));
            return null;
        }
        deviceCache.put(sn, new CachedDevice(device.getId(), device.getSiteId(), sn, now));
        return device;
    }

    private static DeviceInstance toInstance(CachedDevice c) {
        DeviceInstance d = new DeviceInstance();
        d.setId(c.id());
        d.setSiteId(c.siteId());
        d.setSn(c.sn());
        return d;
    }

    /**
     * 停机前冲刷残余，避免丢最后一批。
     */
    @PreDestroy
    void flushOnShutdown() throws InterruptedException {
        // 等一轮定时冲刷；队列非空则再等最多 2 秒
        for (int i = 0; i < 4 && !queue.isEmpty(); i++) {
            TimeUnit.MILLISECONDS.sleep(500);
        }
    }
}
