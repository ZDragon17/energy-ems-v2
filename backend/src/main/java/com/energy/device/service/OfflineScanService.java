package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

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
        List<DeviceInstance> candidates = deviceInstanceMapper.selectList(
                new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getStatus, "online")
                        .lt(DeviceInstance::getLastHeartbeat, threshold));
        if (candidates.isEmpty()) {
            return;
        }
        for (DeviceInstance d : candidates) {
            deviceInstanceMapper.update(null,
                    new LambdaUpdateWrapper<DeviceInstance>()
                            .eq(DeviceInstance::getId, d.getId())
                            .set(DeviceInstance::getStatus, "offline"));
        }
        log.info("OfflineScan: marked {} devices offline", candidates.size());
    }
}
