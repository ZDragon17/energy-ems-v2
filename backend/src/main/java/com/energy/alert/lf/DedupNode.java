package com.energy.alert.lf;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.service.AlertSilenceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 去重收敛节点（责任链第 2 步）。
 *
 * <p>查 alert_record 是否已有同 ruleId 的未恢复记录（active/ack 均属未恢复，
 * ack 仅表示人已知晓、故障未消除）；有则 shouldRun 返回 false，避免重复告警风暴。</p>
 */
@Slf4j
@Component
@Order(20)
@RequiredArgsConstructor
public class DedupNode implements AlertRuleNode {

    private final AlertRecordMapper alertRecordMapper;
    private final AlertSilenceService alertSilenceService;
    /**
     * 本节点中断的任何帧都说明「该设备确有 active 告警 / 处于静默」——两者都会令
     * ThresholdNode 的「该设备近期无 active 告警」负缓存失真。被本节点拦断的帧永远
     * 到不了 NotifyNode（那才是清缓存的位置），若不同步清除，负缓存滞留 TTL(60s)，
     * 期间值回落也不再查库恢复，active 告警超期悬挂（R154 实证）。
     */
    private final ThresholdNode thresholdNode;

    /**
     * 规则处于静默期或同规则+同设备已有未恢复（active/ack）告警则中断。
     * 静默判断前置：用户对规则开启静默后新告警不再产生（isSilenced 走 Redis TTL，
     * 仅在阈值实际命中的帧上触发，频次低）；去重键必须含 deviceId：
     * 全局规则下 A 设备的 active 告警不该屏蔽 B 设备的告警。
     *
     * @param ctx 告警上下文
     * @return true 可继续；false 静默中或已存在未恢复记录
     */
    @Override
    public boolean shouldRun(AlertContext ctx) {
        if (ctx.getRuleId() == null) {
            return false;
        }
        if (alertSilenceService.isSilenced(ctx.getRuleId())) {
            log.debug("alert silenced: ruleId={} deviceId={}", ctx.getRuleId(), ctx.getDeviceId());
            clearNoActiveHint(ctx);
            return false;
        }
        Long cnt = alertRecordMapper.selectCount(new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ctx.getRuleId())
                .eq(ctx.getDeviceId() != null, AlertRecord::getDeviceId, ctx.getDeviceId())
                .in(AlertRecord::getStatus, "active", "ack"));
        if (cnt != null && cnt > 0) {
            log.debug("alert dedup: ruleId={} deviceId={} already active/ack, skip",
                    ctx.getRuleId(), ctx.getDeviceId());
            clearNoActiveHint(ctx);
            return false;
        }
        return true;
    }

    /**
     * 本节点在 shouldRun 阶段完成判定，run 为空实现。
     *
     * @param ctx 告警上下文
     */
    @Override
    public void run(AlertContext ctx) {
        // no-op
    }

    /**
     * 负缓存失真清除：本节点中断的帧已证明该设备存在 active/ack 告警（或处于静默），
     * 与 ThresholdNode 记录的「近期无 active」矛盾，必须立即清除，否则值回落后的
     * 恢复查询会被负缓存挡到 TTL(60s) 到期才执行（R154 实证）。
     */
    private void clearNoActiveHint(AlertContext ctx) {
        Long deviceId = ctx.getDeviceId();
        if (deviceId != null) {
            thresholdNode.noActiveHint.remove(deviceId);
        }
    }
}
