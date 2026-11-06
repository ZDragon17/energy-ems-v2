package com.energy.alert.engine;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 告警离线超时自动恢复任务。
 *
 * <p>告警引擎（AlertEvaluator）仅在设备继续上报且值回落到阈值内时自动恢复；
 * 设备离线/停报后旧告警会永久挂 active，导致告警中心与平台概览"活动告警"数字失真。
 * 本任务定期扫描 active/ack 未恢复告警，关联设备最近遥测时间超过 30 分钟
 * （或设备已删除）即自动置 recovered（第三轮走查 C4 修复）。</p>
 */
@Component
@RequiredArgsConstructor
public class AlertTimeoutRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(AlertTimeoutRecoveryJob.class);

    /** 设备停报判定阈值（分钟）：超过该时长无新遥测视为离线，关联告警自动恢复 */
    private static final long OFFLINE_THRESHOLD_MINUTES = 30;

    private final AlertRecordMapper alertRecordMapper;

    /**
     * 每 5 分钟执行一次：恢复停报超时的活动告警。
     */
    @Scheduled(fixedRate = 5 * 60 * 1000L, initialDelay = 60 * 1000L)
    public void recoverTimeoutAlerts() {
        List<AlertRecord> stale;
        try {
            stale = alertRecordMapper.selectTimeoutActive();
        } catch (Exception e) {
            log.error("alert timeout scan failed", e);
            return;
        }
        if (stale == null || stale.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        int n = 0;
        for (AlertRecord r : stale) {
            try {
                r.setStatus("recovered");
                r.setRecoverTime(now);
                alertRecordMapper.updateById(r);
                n++;
            } catch (Exception e) {
                // 逐条边界：一条锁超时/慢查询不中断本轮剩余恢复（下轮 5min 重扫自愈）
                log.warn("alert timeout recovery failed for id={}: {}", r.getId(), e.getMessage());
            }
        }
        log.warn("alert timeout recovery: {} record(s) auto-recovered (device offline > {}min)",
                n, OFFLINE_THRESHOLD_MINUTES);
    }
}
