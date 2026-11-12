package com.energy.evcs.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 充电会话扫描调度：每 30 秒驱动一次会话状态机（与模拟器上报周期一致，
 * 状态变化最迟一个周期内被捕获）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChargeSessionScanJob {

    private final ChargeSessionService sessionService;

    @Scheduled(fixedRate = 30_000L, initialDelay = 45_000L)
    public void scan() {
        try {
            sessionService.scan();
        } catch (Exception e) {
            // 单轮失败只记日志：下一轮继续，不中断调度
            log.warn("charge session scan round failed: {}", e.getMessage());
        }
    }
}
