package com.energy.alert.lf;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * 阈值匹配节点（责任链第 1 步）。
 *
 * <p>按 metric + enabled=1 查 alert_rule，再按 siteId/deviceId 过滤，
 * 用 op（gt/lt/eq）比对 threshold。命中则把 ruleId/level/message 回填到上下文；
 * 未命中则 shouldRun 返回 false，中断后续节点。</p>
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class ThresholdNode implements AlertRuleNode {

    private final AlertRuleMapper alertRuleMapper;

    /**
     * 只有存在命中的启用规则时才继续。
     *
     * @param ctx 告警上下文
     * @return true 命中；false 未命中
     */
    @Override
    public boolean shouldRun(AlertContext ctx) {
        if (ctx == null || ctx.getMetric() == null || ctx.getValue() == null) {
            return false;
        }
        List<AlertRule> rules = alertRuleMapper.selectList(new LambdaQueryWrapper<AlertRule>()
                .eq(AlertRule::getEnabled, 1)
                .eq(AlertRule::getMetric, ctx.getMetric())
                .and(w -> w.isNull(AlertRule::getDeviceId)
                        .or().eq(ctx.getDeviceId() != null, AlertRule::getDeviceId, ctx.getDeviceId()))
                .and(w -> w.isNull(AlertRule::getSiteId)
                        .or().eq(ctx.getSiteId() != null, AlertRule::getSiteId, ctx.getSiteId())));

        for (AlertRule rule : rules) {
            if (match(rule, ctx.getValue())) {
                ctx.setRuleId(rule.getId());
                ctx.setLevel(rule.getLevel());
                ctx.setMessage(render(rule, ctx));
                return true;
            }
        }
        log.debug("no alert rule matched: metric={}, value={}", ctx.getMetric(), ctx.getValue());
        return false;
    }

    /**
     * 本节点在 shouldRun 阶段已完成回填，run 为空实现。
     *
     * @param ctx 告警上下文
     */
    @Override
    public void run(AlertContext ctx) {
        // no-op
    }

    /**
     * 按 op 比较阈值。
     *
     * @param rule  规则
     * @param value 实际值
     * @return 是否命中
     */
    private boolean match(AlertRule rule, BigDecimal value) {
        BigDecimal t = rule.getThreshold();
        if (t == null) {
            return false;
        }
        int c = value.compareTo(t);
        return switch (rule.getOp() == null ? "" : rule.getOp()) {
            case "gt" -> c > 0;
            case "lt" -> c < 0;
            case "eq" -> c == 0;
            default -> false;
        };
    }

    /**
     * 渲染告警消息。
     *
     * @param rule 规则
     * @param ctx  上下文
     * @return 消息
     */
    private String render(AlertRule rule, AlertContext ctx) {
        String tpl = rule.getMessageTpl();
        if (tpl == null || tpl.isBlank()) {
            tpl = "告警：{metric}={value} {op} {threshold}";
        }
        return tpl
                .replace("{metric}", String.valueOf(ctx.getMetric()))
                .replace("{value}", String.valueOf(ctx.getValue()))
                .replace("{threshold}", String.valueOf(rule.getThreshold()))
                .replace("{op}", String.valueOf(rule.getOp()));
    }
}
