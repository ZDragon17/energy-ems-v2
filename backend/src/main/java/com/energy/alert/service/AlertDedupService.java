package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 告警去重 / 合并服务。
 *
 * <p>同一规则若已有未恢复告警记录（active/ack 均属未恢复，ack 仅表示人已知晓、故障未消除）：</p>
 * <ul>
 *   <li>距上次发生 &lt; 静默窗口（默认 30 分钟，可配 energy.alert.silence-minutes）→ {@link #shouldSuppress} 返回 true，不产生新告警；</li>
 *   <li>超过静默窗口 → 不 suppress，由调用方走 {@link #mergeOccurrence} 把该未恢复记录的 occur_time / value 合并刷新，不新建记录。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AlertDedupService {

    private static final Logger log = LoggerFactory.getLogger(AlertDedupService.class);

    private final AlertRecordMapper alertRecordMapper;

    /** 静默窗口（分钟），默认 30 分钟。 */
    @Value("${energy.alert.silence-minutes:30}")
    private long silenceMinutes;

    /**
     * 判断本次告警是否应被抑制（去重）。
     *
     * @param ruleId   规则ID
     * @param deviceId 设备ID（可空）
     * @param metric   指标名
     * @param value    本次触发值
     * @return true=抑制（已有未恢复记录且在静默窗口内）；false=放行（无未恢复记录或已超窗口）
     */
    public boolean shouldSuppress(Long ruleId, Long deviceId, String metric, BigDecimal value) {
        AlertRecord active = findActive(ruleId, deviceId);
        if (active == null || active.getOccurTime() == null) {
            return false;
        }
        long minutesSince = Duration.between(active.getOccurTime(), LocalDateTime.now()).toMinutes();
        boolean suppress = minutesSince < silenceMinutes;
        if (suppress) {
            log.debug("alert suppressed: ruleId={} deviceId={} minutesSince={} < window={}",
                    ruleId, deviceId, minutesSince, silenceMinutes);
        }
        return suppress;
    }

    /**
     * 查询该规则当前最新的未恢复告警记录（active/ack，按发生时间倒序取第一条）。
     *
     * @param ruleId   规则ID
     * @param deviceId 设备ID（可空，非空时附加设备过滤）
     * @return 未恢复记录；不存在返回 null
     */
    public AlertRecord findActive(Long ruleId, Long deviceId) {
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ruleId)
                .in(AlertRecord::getStatus, "active", "ack")
                .orderByDesc(AlertRecord::getOccurTime)
                .last("LIMIT 1");
        if (deviceId != null) {
            q.eq(AlertRecord::getDeviceId, deviceId);
        }
        List<AlertRecord> list = alertRecordMapper.selectList(q);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 合并一次新告警到已有未恢复记录：刷新发生时间与触发值，不新建记录。
     *
     * @param active 已有未恢复记录（active/ack）
     * @param value  本次新触发值
     */
    public void mergeOccurrence(AlertRecord active, BigDecimal value) {
        active.setValue(value);
        active.setOccurTime(LocalDateTime.now());
        alertRecordMapper.updateById(active);
        log.info("alert merged: id={} ruleId={} newValue={}", active.getId(), active.getRuleId(), value);
    }

    /**
     * 把该规则下所有未恢复（active/ack）记录标记为 recovered（设备值回落到阈值内时调用）。
     * 恢复保留 ackTime（条件更新只写 status/recoverTime 两列）。
     *
     * @param ruleId   规则ID
     * @param deviceId 设备ID（可空，非空时只恢复该设备的记录）
     * @return 本次完成状态迁移的记录数
     */
    public int recoverActive(Long ruleId, Long deviceId) {
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ruleId)
                .in(AlertRecord::getStatus, "active", "ack");
        if (deviceId != null) {
            q.eq(AlertRecord::getDeviceId, deviceId);
        }
        LocalDateTime now = LocalDateTime.now();
        int recovered = 0;
        for (AlertRecord r : alertRecordMapper.selectList(q)) {
            recovered += markRecovered(r.getId(), now);
        }
        return recovered;
    }

    /**
     * 值回落自动恢复（责任链未命中路径）：把该设备在本批规则下的未恢复（active/ack）记录批量恢复。
     *
     * <p>替代旧单体 AlertEvaluator 的逐规则 recoverActive（其已无生产调用方）：
     * 单条 IN 查询覆盖该 metric 命中范围内的全部规则，避免逐规则逐帧查库。
     * 恢复保留 ackTime（条件更新只写 status/recoverTime 两列）。</p>
     *
     * @param ruleIds  本次遥测 metric 命中范围内的启用规则ID（非空）
     * @param deviceId 设备ID（可空）
     * @return 本次完成状态迁移的记录数
     */
    public int recoverForRules(List<Long> ruleIds, Long deviceId) {
        if (ruleIds == null || ruleIds.isEmpty()) {
            return 0;
        }
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<AlertRecord>()
                .in(AlertRecord::getRuleId, ruleIds)
                .in(AlertRecord::getStatus, "active", "ack");
        if (deviceId != null) {
            q.eq(AlertRecord::getDeviceId, deviceId);
        }
        List<AlertRecord> actives = alertRecordMapper.selectList(q);
        if (actives.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        int recovered = 0;
        for (AlertRecord r : actives) {
            recovered += markRecovered(r.getId(), now);
        }
        return recovered;
    }

    /**
     * 条件恢复单条：仅当该行仍处未恢复（active/ack）时写 recovered + recoverTime。
     * 只 set status/recoverTime 两列而非整实体回写——并发确认写入的 ackTime 不会被覆盖；
     * 已 recovered 的行不重复更新，天然幂等。
     *
     * @return 1=本调用完成状态迁移；0=记录已被并发路径恢复
     */
    private int markRecovered(Long id, LocalDateTime now) {
        return markRecovered(id, now, "value");
    }

    /** 同上，reason 记录恢复路径（value=值回落 / timeout=停报 / manual=人工）。 */
    private int markRecovered(Long id, LocalDateTime now, String reason) {
        int updated = alertRecordMapper.update(null, new LambdaUpdateWrapper<AlertRecord>()
                .set(AlertRecord::getStatus, "recovered")
                .set(AlertRecord::getRecoverTime, now)
                .set(AlertRecord::getRecoverReason, reason)
                .eq(AlertRecord::getId, id)
                .in(AlertRecord::getStatus, "active", "ack"));
        if (updated > 0) {
            log.info("alert recovered: id={} recoverTime={}", id, now);
        }
        return updated;
    }
}
