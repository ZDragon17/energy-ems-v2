package com.energy.alert.lf;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.realtime.RealtimePushService;
import com.energy.alert.eventbus.AlertEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 通知节点（责任链第 3 步）。
 *
 * <p>写 alert_record（status=active）+ 告警事件发布：总线启用时经
 * {@link AlertEventPublisher} 发布到 Kafka（SSE/Webhook 下游在消费线程解耦执行），
 * 总线不可用回退直连 SSE 推送 + webhook（历史行为）。按 level 打日志：
 * urgent 打 error、important 打 warn、info 打 info。下游任何异常不影响落库主链路。</p>
 */
@Slf4j
@Component
@Order(30)
@RequiredArgsConstructor
public class NotifyNode implements AlertRuleNode {

    private final AlertRecordMapper alertRecordMapper;
    private final BusinessMetrics metrics;
    private final RealtimePushService realtimePushService;
    private final WebhookNotifier webhookNotifier;
    private final ObjectProvider<AlertEventPublisher> alertEventPublisher;
    private final ThresholdNode thresholdNode;

    /**
     * 始终执行。
     *
     * @param ctx 告警上下文
     * @return true
     */
    @Override
    public boolean shouldRun(AlertContext ctx) {
        return true;
    }

    /**
     * 落 alert_record 并按级别打日志。
     *
     * @param ctx 告警上下文
     */
    @Override
    public void run(AlertContext ctx) {
        AlertRecord rec = new AlertRecord();
        rec.setTenantId(ctx.getTenantId());
        rec.setSiteId(ctx.getSiteId());
        rec.setDeviceId(ctx.getDeviceId());
        rec.setRuleId(ctx.getRuleId());
        rec.setLevel(ctx.getLevel());
        rec.setMetric(ctx.getMetric());
        rec.setValue(ctx.getValue());
        rec.setMessage(ctx.getMessage());
        rec.setStatus("active");
        rec.setOccurTime(LocalDateTime.now());
        alertRecordMapper.insert(rec);
        metrics.alertTriggered(ctx.getLevel());
        // 清除恢复负缓存提示：设备现已有 active 告警，后续值回落帧必须真实查库才能即时恢复
        // （ThresholdNode 的 60s「无 active」提示否则会延迟恢复一个 TTL）
        if (ctx.getDeviceId() != null) {
            thresholdNode.noActiveHint.remove(ctx.getDeviceId());
        }
        // 告警事件解耦：总线优先（SSE/Webhook 下游在 Kafka 消费线程执行，不占评估线程），
        // 总线未启用或发布失败（publish 返回 false：Kafka 抖动/3s 超时）回退直连（历史行为）
        AlertEventPublisher publisher = alertEventPublisher.getIfAvailable();
        boolean dispatched = false;
        if (publisher != null) {
            dispatched = publisher.publish(rec);
        }
        if (!dispatched) {
            try {
                realtimePushService.alertFired(rec.getTenantId(), rec.getSiteId(), rec.getDeviceId(),
                        rec.getRuleId(), rec.getId(), rec.getLevel(), rec.getMetric(), rec.getValue(), rec.getMessage());
            } catch (Exception e) {
                // 推送异常不回滚告警落库：记录即可，前端仍有轮询兜底
                log.warn("alert realtime push failed: ruleId={}", ctx.getRuleId(), e);
            }
            // 站外通知（未配置 webhook-url 时内部空操作）：任何异常不外抛，不阻断主链路
            try {
                webhookNotifier.send(rec.getTenantId(), rec.getSiteId(), rec.getId(), rec.getRuleId(),
                        rec.getLevel(), rec.getMetric(), rec.getValue(), rec.getMessage());
            } catch (Exception e) {
                log.warn("alert webhook notify failed: ruleId={}", ctx.getRuleId(), e);
            }
        }

        String level = ctx.getLevel() == null ? "" : ctx.getLevel();
        switch (level) {
            case "urgent" -> log.error("alert fired: ruleId={} level={} value={} msg={}",
                    ctx.getRuleId(), level, ctx.getValue(), ctx.getMessage());
            case "important" -> log.warn("alert fired: ruleId={} level={} value={} msg={}",
                    ctx.getRuleId(), level, ctx.getValue(), ctx.getMessage());
            default -> log.info("alert fired: ruleId={} level={} value={} msg={}",
                    ctx.getRuleId(), level, ctx.getValue(), ctx.getMessage());
        }
    }
}
