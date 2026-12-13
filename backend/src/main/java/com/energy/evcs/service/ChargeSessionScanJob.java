package com.energy.evcs.service;

import com.energy.common.support.LeaseLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 充电会话扫描调度：每 30 秒驱动一次会话状态机（与模拟器上报周期一致，
 * 状态变化最迟一个周期内被捕获）。
 *
 * <p>多实例（横向扩展批次 v4.1 §2）：LeaseLock fail-open 让双实例只有一台执行扫描；
 * Redis 故障时放行双跑——正确性由 V75 索引 + 证据复验兜底（开单 ON CONFLICT、
 * 结算原子 UPDATE、设备级咨询锁），重复扫描无害。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChargeSessionScanJob {

    private final ChargeSessionService sessionService;
    private final LeaseLock leaseLock;

    @Scheduled(fixedRate = 30_000L, initialDelay = 45_000L)
    public void scan() {
        try {
            leaseLock.tryWithLease("energy:lease:charge-session-scan",
                    Duration.ofSeconds(60), sessionService::scan);
        } catch (Exception e) {
            // 单轮失败只记日志：下一轮继续，不中断调度
            log.warn("charge session scan round failed: {}", e.getMessage());
        }
    }
}
