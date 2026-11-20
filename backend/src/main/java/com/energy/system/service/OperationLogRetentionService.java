package com.energy.system.service;

import com.energy.common.support.LeaseLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 操作日志保留：每天 02:10 清理超过保留期的审计日志。
 *
 * <p>背景（架构走查）：sys_operation_log 只写不清（走查时 2841 行 / 12 天积累，
 * params 列存完整请求体），长尾膨胀会让列表查询变慢。保留期默认 90 天，可配
 * {@code energy.audit.operation-log-retention-days}（设 0 = 关闭清理，审计要求全量
 * 留存的环境用）。删除走分批（每批 5000 行）避免长事务锁表。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperationLogRetentionService {

    private static final int BATCH_SIZE = 5000;
    private static final int MAX_BATCHES = 200;

    private final JdbcTemplate jdbc;
    private final LeaseLock leaseLock;

    /** 保留天数：默认 90；0 = 关闭清理（审计全量留存） */
    @Value("${energy.audit.operation-log-retention-days:90}")
    private int retentionDays;

    /** 每天 02:10 执行（避开 00:30 日账单与 01:00 月账单、01:30 策略评估的调度窗口）。 */
    @Scheduled(cron = "0 10 2 * * *")
    public void purge() {
        if (retentionDays <= 0) {
            return;
        }
        leaseLock.tryWithLease("energy:lease:operation-log-retention",
                Duration.ofMinutes(30), this::purgeUnderLease);
    }

    private void purgeUnderLease() {
        long total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            int n = jdbc.update(
                    "DELETE FROM sys_operation_log WHERE id IN ("
                            + "SELECT id FROM sys_operation_log WHERE create_time < LOCALTIMESTAMP - "
                            + "make_interval(days => ?) LIMIT " + BATCH_SIZE + ")",
                    retentionDays);
            total += n;
            if (n < BATCH_SIZE) {
                break;
            }
        }
        if (total > 0) {
            log.info("操作日志保留清理完成: retentionDays={} deleted={}", retentionDays, total);
        }
    }
}
