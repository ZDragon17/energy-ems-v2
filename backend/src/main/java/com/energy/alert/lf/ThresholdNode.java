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
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 阈值匹配节点（责任链第 1 步）。
 *
 * <p>按 metric + enabled=1 查 alert_rule（60 秒缓存，遥测逐帧直查会打爆 DB），
 * 再按 siteId/deviceId 过滤，用 op（gt/lt/eq）比对 threshold。命中则把
 * ruleId/level/message 回填到上下文；未命中则 shouldRun 返回 false，中断后续节点。</p>
 */
@Slf4j
@Component
@Order(10)
@RequiredArgsConstructor
public class ThresholdNode implements AlertRuleNode {

    /** 规则缓存 TTL（毫秒）：规则变更最迟 60 秒生效 */
    private static final long RULE_CACHE_TTL_MS = 60_000L;

    /** 规则缓存条目上限：超过整体失效（防恶意 metric 字符串撑爆内存） */
    private static final int RULE_CACHE_MAX_ENTRIES = 512;

    private final AlertRuleMapper alertRuleMapper;

    /** metric → 启用规则缓存（内存按 device/site 过滤，避免逐帧不同条件各查一次） */
    private final Map<String, CachedRules> ruleCache = new ConcurrentHashMap<>();

    private record CachedRules(List<AlertRule> rules, long cachedAt) {
    }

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
        for (AlertRule rule : rulesFor(ctx.getMetric())) {
            if (!scopeMatches(rule, ctx)) {
                continue;
            }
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

    /** 取该 metric 的启用规则（60 秒缓存；过期后重查回填；超阈值整体清空防无界增长） */
    private List<AlertRule> rulesFor(String metric) {
        CachedRules cached = ruleCache.get(metric);
        if (cached != null && System.currentTimeMillis() - cached.cachedAt() < RULE_CACHE_TTL_MS) {
            return cached.rules();
        }
        // 防御：metric 来自设备上报（已限长），但缓存 key 仍可能随非法指标无限增长——
        // 超过上限整体失效重查，宁可多查几次库也不内存泄漏
        if (ruleCache.size() > RULE_CACHE_MAX_ENTRIES) {
            ruleCache.clear();
        }
        List<AlertRule> rules = alertRuleMapper.selectList(new LambdaQueryWrapper<AlertRule>()
                .eq(AlertRule::getEnabled, 1)
                .eq(AlertRule::getMetric, metric));
        ruleCache.put(metric, new CachedRules(rules, System.currentTimeMillis()));
        return rules;
    }

    /** 规则的 device/site 范围过滤：规则未限定（null）视为全量，限定则必须精确匹配 */
    private boolean scopeMatches(AlertRule rule, AlertContext ctx) {
        return (rule.getDeviceId() == null || Objects.equals(rule.getDeviceId(), ctx.getDeviceId()))
                && (rule.getSiteId() == null || Objects.equals(rule.getSiteId(), ctx.getSiteId()));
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
