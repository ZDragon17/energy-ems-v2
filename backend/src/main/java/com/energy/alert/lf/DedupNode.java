package com.energy.alert.lf;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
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
    private final com.energy.alert.service.AlertSilenceService alertSilenceService;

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
            return false;
        }
        Long cnt = alertRecordMapper.selectCount(new LambdaQueryWrapper<AlertRecord>()
                .eq(AlertRecord::getRuleId, ctx.getRuleId())
                .eq(ctx.getDeviceId() != null, AlertRecord::getDeviceId, ctx.getDeviceId())
                .in(AlertRecord::getStatus, "active", "ack"));
        if (cnt != null && cnt > 0) {
            log.debug("alert dedup: ruleId={} deviceId={} already active/ack, skip",
                    ctx.getRuleId(), ctx.getDeviceId());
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
}
