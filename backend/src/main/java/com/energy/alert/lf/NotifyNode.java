package com.energy.alert.lf;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.event.AlertPersistedEvent;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.realtime.RealtimePushService;
import com.energy.common.support.ClusterSignals;
import com.energy.alert.eventbus.AlertEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 通知节点（责任链第 3 步）。
 *
 * <p>写 alert_record（status=active）+ 告警事件发布：总线启用时经
 * {@link AlertEventPublisher} 发布到 Kafka（SSE/Webhook 下游在消费线程解耦执行）。
 * 总线未启用时直连 SSE 推送 + webhook（历史行为）；<b>总线启用后不再回退直连</b>——
 * 发布失败记录投递错误，已入库的告警仍可查询。</p>
 *
 * <p>V74 部分唯一索引保证同一 (rule_id, device_id) 至多一条 active/ack。
 * INSERT 返回 1 时才计数并发布。</p>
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
    private final ClusterSignals clusterSignals;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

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
        boolean inserted = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            if (alertRecordMapper.insertOnConflictSkip(rec) == 0) {
                return false;
            }
            if (ctx.isAutoWorkOrder() && rec.getSiteId() != null) {
                // 事件化解耦：alert 不再编译期依赖 workorder。同步发布（非 @TransactionalEventListener）
                // 保证订阅方在本事务内建单，与原 createForNewAlert 的 MANDATORY 语义等价。
                eventPublisher.publishEvent(new AlertPersistedEvent(rec));
            }
            return true;
        }));
        if (!inserted) {
            // 他实例已为该 (ruleId, deviceId) 建了 active/ack 行：本实例到此为止，
            // 不清负缓存提示之外的任何副作用（不推送、不计数、不发布）。
            // F3：也清除 noActiveHint——设备现在确实有 active 告警（他实例建的），
            // 后续值回落帧必须真实查库才能即时恢复。
            thresholdNode.clearNoActiveHint(ctx.getDeviceId(), ctx.getMetric());
            log.debug("alert dedup conflict: another instance created record ruleId={} deviceId={}",
                    ctx.getRuleId(), ctx.getDeviceId());
            return;
        }
        metrics.alertTriggered(ctx.getLevel());
        if (ctx.getDeviceId() != null && ctx.getMetric() != null) {
            clusterSignals.evictAfterCommit(ClusterSignals.Cache.ALERT_ACTIVITY,
                    ThresholdNode.recoveryKey(ctx.getDeviceId(), ctx.getMetric()));
        }
        AlertEventPublisher publisher = alertEventPublisher.getIfAvailable();
        if (publisher != null && publisher.publish(rec)) {
            return;
        }
        if (publisher != null) {
            // 发布失败（Kafka 不可达/超时）：回退本实例直连（门④复审 major——urgent 告警
            // 不能因总线抖动静默丢失）。本实例是唯一创建者（insert 恰 1 行），直连不构成
            // 重复；极端情况（服务端已入列但客户端超时误判失败）会双发，webhook 接收方
            // 按 alert id 幂等（与重平衡重投同一口径，HORIZONTAL-SCALE.md 残余已登记）。
            log.error("event=alert.event.publish.failed ruleId={} recordId={} note=fall back to direct push",
                    ctx.getRuleId(), rec.getId());
        }
        {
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
