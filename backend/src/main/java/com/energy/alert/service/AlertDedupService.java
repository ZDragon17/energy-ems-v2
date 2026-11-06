package com.energy.alert.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
 * <p>同一规则若已有 active 告警记录：</p>
 * <ul>
 *   <li>距上次发生 &lt; 静默窗口（默认 30 分钟，可配 energy.alert.silence-minutes）→ {@link #shouldSuppress} 返回 true，不产生新告警；</li>
 *   <li>超过静默窗口 → 不 suppress，由调用方走 {@link #mergeOccurrence} 把该 active 记录的 occur_time / value 合并刷新，不新建记录。</li>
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
     * @return true=抑制（已有 active 且在静默窗口内）；false=放行（无 active 或已超窗口）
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
     * 查询该规则当前最新的 active 告警记录（按发生时间倒序取第一条）。
     *
     * @param ruleId   规则ID
     * @param deviceId 设备ID（可空，非空时附加设备过滤）
     * @return active 记录；不存在返回 null
     */
    public AlertRecord findActive(Long ruleId, Long deviceId) {
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ruleId)
                .eq(AlertRecord::getStatus, "active")
                .orderByDesc(AlertRecord::getOccurTime)
                .last("LIMIT 1");
        if (deviceId != null) {
            q.eq(AlertRecord::getDeviceId, deviceId);
        }
        List<AlertRecord> list = alertRecordMapper.selectList(q);
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 合并一次新告警到已有 active 记录：刷新发生时间与触发值，不新建记录。
     *
     * @param active 已有 active 记录
     * @param value  本次新触发值
     */
    public void mergeOccurrence(AlertRecord active, BigDecimal value) {
        active.setValue(value);
        active.setOccurTime(LocalDateTime.now());
        alertRecordMapper.updateById(active);
        log.info("alert merged: id={} ruleId={} newValue={}", active.getId(), active.getRuleId(), value);
    }

    /**
     * 把该规则下所有 active 记录标记为 recovered（设备值回落到阈值内时调用）。
     *
     * @param ruleId   规则ID
     * @param deviceId 设备ID（可空，非空时只恢复该设备的 active）
     * @return 被恢复的记录数
     */
    public int recoverActive(Long ruleId, Long deviceId) {
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ruleId)
                .eq(AlertRecord::getStatus, "active");
        if (deviceId != null) {
            q.eq(AlertRecord::getDeviceId, deviceId);
        }
        List<AlertRecord> actives = alertRecordMapper.selectList(q);
        LocalDateTime now = LocalDateTime.now();
        for (AlertRecord r : actives) {
            r.setStatus("recovered");
            r.setRecoverTime(now);
            alertRecordMapper.updateById(r);
            log.info("alert recovered: id={} ruleId={}", r.getId(), ruleId);
        }
        return actives.size();
    }

    /**
     * 值回落自动恢复（责任链未命中路径）：把该设备在本批规则下的 active 记录批量恢复。
     *
     * <p>替代旧单体 AlertEvaluator 的逐规则 recoverActive（其已无生产调用方）：
     * 单条 IN 查询覆盖该 metric 命中范围内的全部规则，避免逐规则逐帧查库。</p>
     *
     * @param ruleIds  本次遥测 metric 命中范围内的启用规则ID（非空）
     * @param deviceId 设备ID（可空）
     * @return 被恢复的记录数
     */
    public int recoverForRules(List<Long> ruleIds, Long deviceId) {
        if (ruleIds == null || ruleIds.isEmpty()) {
            return 0;
        }
        LambdaQueryWrapper<AlertRecord> q = new LambdaQueryWrapper<AlertRecord>()
                .in(AlertRecord::getRuleId, ruleIds)
                .eq(AlertRecord::getStatus, "active");
        if (deviceId != null) {
            q.eq(AlertRecord::getDeviceId, deviceId);
        }
        List<AlertRecord> actives = alertRecordMapper.selectList(q);
        if (actives.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        for (AlertRecord r : actives) {
            r.setStatus("recovered");
            r.setRecoverTime(now);
            alertRecordMapper.updateById(r);
            log.info("alert recovered on value-normal: id={} ruleId={}", r.getId(), r.getRuleId());
        }
        return actives.size();
    }
}
