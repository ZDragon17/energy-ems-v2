package com.energy.alert.lf;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 通知节点（责任链第 3 步）。
 *
 * <p>写 alert_record（status=active），按 level 打日志：
 * urgent 打 error、important 打 warn、info 打 info。
 * 后续接 RocketMQ / 短信通知留 TODO。</p>
 */
@Slf4j
@Component
@Order(30)
@RequiredArgsConstructor
public class NotifyNode implements AlertRuleNode {

    private final AlertRecordMapper alertRecordMapper;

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

        String level = ctx.getLevel() == null ? "" : ctx.getLevel();
        switch (level) {
            case "urgent" -> log.error("alert fired: ruleId={} level={} value={} msg={}",
                    ctx.getRuleId(), level, ctx.getValue(), ctx.getMessage());
            case "important" -> log.warn("alert fired: ruleId={} level={} value={} msg={}",
                    ctx.getRuleId(), level, ctx.getValue(), ctx.getMessage());
            default -> log.info("alert fired: ruleId={} level={} value={} msg={}",
                    ctx.getRuleId(), level, ctx.getValue(), ctx.getMessage());
        }
        // TODO: 接入 RocketMQ 通知消费者 / 短信网关
    }
}
