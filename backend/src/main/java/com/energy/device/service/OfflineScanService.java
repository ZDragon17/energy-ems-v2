package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 设备离线判定定时任务：每 5 分钟扫描一次。
 *
 * <p>规则：now - last_heartbeat &gt; offline-cycle × 5 分钟 且 当前不是 fault（人工介入态）→ offline。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OfflineScanService {

    private final DeviceInstanceMapper deviceInstanceMapper;

    /** 离线倍数：超过 N 个采集周期未上报 */
    @Value("${energy.offline-cycle:3}")
    private int offlineCycle;

    /**
     * 固定速率扫描：5 分钟一次。
     */
    @Scheduled(fixedRate = 5 * 60 * 1000L)
    public void scanOffline() {
        LocalDateTime threshold = LocalDateTime.now().minusMinutes((long) offlineCycle * 5);
        // 单条 UPDATE 带阈值条件：候选查出后设备可能刚好上报心跳，
        // UPDATE 里复检 last_heartbeat < threshold 防误杀（竞态窗口）
        int marked = deviceInstanceMapper.update(null,
                new LambdaUpdateWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getStatus, "online")
                        .lt(DeviceInstance::getLastHeartbeat, threshold)
                        .set(DeviceInstance::getStatus, "offline"));
        if (marked > 0) {
            log.info("OfflineScan: marked {} devices offline", marked);
        }
    }
}
