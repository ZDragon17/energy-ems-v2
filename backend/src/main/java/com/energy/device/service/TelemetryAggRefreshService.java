package com.energy.device.service;

import com.energy.common.support.LeaseLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 遥测聚合层刷新定时任务（M1.2，每 5 分钟一次）。
 *
 * <p>兜底路径（纯 PG 物化视图）下刷新 hourly/daily 聚合，Dashboard 24h 曲线
 * 从聚合层读取；TimescaleDB 路径下 refresh_telemetry_aggs() 为空操作，
 * 连续聚合由 TS 调度自动增量刷新，本任务不产生额外开销。</p>
 *
 * <p>多实例（v4.1 §2）：LeaseLock fail-open——refresh_telemetry_aggs() 幂等，
 * 双跑无害；漏刷新会拉长兜底路径时效窗口，故 fail-open 而非 fail-closed。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelemetryAggRefreshService {

    private final JdbcTemplate jdbcTemplate;
    private final LeaseLock leaseLock;

    /**
     * 固定速率刷新：5 分钟一次（对齐 V5 兜底路径物化视图时效要求）。
     */
    @Scheduled(fixedRate = 5 * 60 * 1000L, initialDelay = 60 * 1000L)
    public void refreshAggs() {
        leaseLock.tryWithLease("energy:lease:telemetry-agg-refresh",
                Duration.ofMinutes(4), this::refreshUnderLease);
    }

    void refreshUnderLease() {
        com.energy.common.context.TenantContext.clear();
        try (com.energy.common.observability.LogContext ignored =
                     com.energy.common.observability.LogContext.task("telemetry.aggregate.refresh")) {
            try {
                jdbcTemplate.execute("SELECT refresh_telemetry_aggs()");
                log.debug("event=telemetry.aggregate.refresh.completed");
            } catch (Exception e) {
                log.error("event=telemetry.aggregate.refresh.failed", e);
            }
        } finally {
            com.energy.common.context.TenantContext.clear();
        }
    }
}
