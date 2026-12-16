package com.energy.alert.lf;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRuleMapper;
import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 阈值匹配节点（责任链第 1 步）。
 *
 * <p>按 metric + enabled=1 查 alert_rule（60 秒缓存，遥测逐帧直查会打爆 DB），
 * 再按 siteId/deviceId 过滤，用 op（gt/lt/eq）比对 threshold。命中则把
 * ruleId/level/message 回填到上下文；未命中则把本设备在该 metric 规则范围内的
 * active 告警批量恢复（值回落自动恢复），再中断后续节点。</p>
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

    /** 恢复负缓存 TTL（毫秒）：恢复查询 0 行后该时长内跳过查库（正常帧热路径保护） */
    private static final long NO_ACTIVE_HINT_TTL_MS = 60_000L;

    private final AlertRuleMapper alertRuleMapper;
    private final com.energy.alert.service.AlertDedupService alertDedupService;

    /** 设备与指标范围的无活动告警提示。 */
    private final Map<String, Long> noActiveHint = new ConcurrentHashMap<>();
    private final CacheGeneration recoveryGeneration = new CacheGeneration();

    /** metric → 启用规则缓存（内存按 device/site 过滤，避免逐帧不同条件各查一次） */
    private final Map<String, CachedRules> ruleCache = new ConcurrentHashMap<>();
    private final CacheGeneration ruleGeneration = new CacheGeneration();

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.ALERT_RULE) {
            ruleGeneration.evict(ruleCache::clear);
            recoveryGeneration.evict(noActiveHint::clear);
        } else if (eviction.cache() == ClusterSignals.Cache.ALERT_ACTIVITY) {
            recoveryGeneration.evict(() -> noActiveHint.remove(eviction.key()));
        }
    }

    static String recoveryKey(Long deviceId, String metric) {
        return deviceId + ":" + metric;
    }

    void clearNoActiveHint(Long deviceId, String metric) {
        if (deviceId != null && metric != null) {
            recoveryGeneration.evict(() -> noActiveHint.remove(recoveryKey(deviceId, metric)));
        }
    }

    private record CachedRules(List<AlertRule> rules, long cachedAt) {
    }

    /**
     * 只有存在命中的启用规则时才继续。命中路径同步对本帧未命中的 scope 规则做值回落恢复
     * （多规则同 metric：设备曾在高阈值规则下产生 active，现值仍命中低阈值规则——若只在
     * 全 miss 时恢复，该 active 会挂到设备停报为止）。
     *
     * @param ctx 告警上下文
     * @return true 命中；false 未命中
     */
    @Override
    public boolean shouldRun(AlertContext ctx) {
        if (ctx == null || ctx.getMetric() == null || ctx.getValue() == null) {
            return false;
        }
        long recoverySnapshot = recoveryGeneration.snapshot();
        List<AlertRule> scoped = scopedRules(ctx.getMetric(), ctx);
        Long hitRuleId = null;
        for (AlertRule rule : scoped) {
            if (match(rule, ctx.getValue())) {
                ctx.setRuleId(rule.getId());
                ctx.setLevel(rule.getLevel());
                ctx.setMessage(render(rule, ctx));
                ctx.setAutoWorkOrder(Boolean.TRUE.equals(rule.getAutoWorkOrder()));
                hitRuleId = rule.getId();
                break;
            }
        }
        // 值回落恢复：scope 内除本帧命中规则外的全部规则（全 miss 时 = 全部 scope 规则）
        recoverStale(ctx, scoped, hitRuleId, recoverySnapshot);
        return hitRuleId != null;
    }

    /**
     * scope 内启用规则（复用 metric 规则缓存，内存租户/站点/设备过滤）。
     *
     * <p>命中确定性（复核 R14 核实）：rulesFor 已按 {@link AlertRule#MATCH_ORDER}
     * （站点规则优先 → sort 升序 → id 降序）稳定排序，DB 返回序/插入序不影响命中选择；
     * 「同帧多规则命中取谁」是已固化的产品契约（画板 sort 决定，非严重度优先），
     * 且去重按 ruleId+device 维度，已有普通告警不跨规则阻止新告警落库。</p>
     */
    private List<AlertRule> scopedRules(String metric, AlertContext ctx) {
        List<AlertRule> scoped = new ArrayList<>();
        for (AlertRule rule : rulesFor(metric)) {
            if (scopeMatches(rule, ctx)) {
                scoped.add(rule);
            }
        }
        return scoped;
    }

    /**
     * 值回落自动恢复：把该设备在 scope 规则（排除本帧命中的规则）下的 active 记录批量置
     * recovered。全未命中的查询覆盖设备在该指标下的全部规则，可以缓存 0 行结果。
     * 命中时只处理其他规则，直接查库。
     */
    private void recoverStale(AlertContext ctx, List<AlertRule> scoped, Long hitRuleId, long snapshot) {
        Long deviceId = ctx.getDeviceId();
        if (scoped.isEmpty() || deviceId == null) {
            return;
        }
        String key = recoveryKey(deviceId, ctx.getMetric());
        long now = System.currentTimeMillis();
        boolean fullMiss = hitRuleId == null;
        if (fullMiss) {
            Long recoverableUntil = noActiveHint.get(key);
            if (recoverableUntil != null && now < recoverableUntil && snapshot == recoveryGeneration.snapshot()) {
                return;
            }
        }
        try {
            List<Long> ruleIds = scoped.stream()
                    .map(AlertRule::getId)
                    .filter(id -> !id.equals(hitRuleId))
                    .toList();
            if (ruleIds.isEmpty()) {
                return;
            }
            int n = alertDedupService.recoverForRules(ruleIds, deviceId);
            if (n > 0) {
                log.info("alert auto-recovered on normal value: metric={} deviceId={} count={}",
                        ctx.getMetric(), deviceId, n);
            } else if (fullMiss) {
                recoveryGeneration.storeIfCurrent(snapshot, () -> {
                    if (noActiveHint.size() >= 10_000 && !noActiveHint.containsKey(key)) {
                        noActiveHint.clear();
                    }
                    noActiveHint.put(key, now + NO_ACTIVE_HINT_TTL_MS);
                });
            }
        } catch (Exception e) {
            // 恢复失败不阻断链路（负缓存未置位，下一帧会再尝试）
            log.warn("alert recover-on-miss failed: metric={} deviceId={}", ctx.getMetric(), deviceId, e);
        }
    }

    /** 取该 metric 的启用规则（60 秒缓存；过期后重查回填；超阈值整体清空防无界增长） */
    private List<AlertRule> rulesFor(String metric) {
        long now = System.currentTimeMillis();
        CachedRules cached = ruleCache.get(metric);
        if (cached != null && now - cached.cachedAt() < RULE_CACHE_TTL_MS) {
            return cached.rules();
        }
        long snapshot = ruleGeneration.snapshot();
        List<AlertRule> rules = new ArrayList<>(alertRuleMapper.selectList(new LambdaQueryWrapper<AlertRule>()
                .eq(AlertRule::getEnabled, 1)
                // 平台模板行（is_template=1，tenant_id=1）只供一键引用，不参与真实匹配：
                // 否则租户 1 的设备会按模板触发真实告警（全量走查 slices/04 P1-1）
                .eq(AlertRule::getIsTemplate, 0)
                .eq(AlertRule::getMetric, metric)));
        // 命中即停：顺序决定哪条规则生效，必须确定（原无 ORDER BY，随堆表行序漂移）
        rules.sort(AlertRule.MATCH_ORDER);
        ruleGeneration.storeIfCurrent(snapshot, () -> {
            if (ruleCache.size() >= RULE_CACHE_MAX_ENTRIES && !ruleCache.containsKey(metric)) {
                ruleCache.clear();
            }
            ruleCache.put(metric, new CachedRules(rules, now));
        });
        return rules;
    }

    /**
     * 规则范围过滤：必须同租户（缓存按 metric 跨租户共享，租户在内存里隔离）；
     * device/site 未限定（null）视为全量，限定则必须精确匹配。
     */
    private boolean scopeMatches(AlertRule rule, AlertContext ctx) {
        return Objects.equals(rule.getTenantId(), ctx.getTenantId())
                && (rule.getDeviceId() == null || Objects.equals(rule.getDeviceId(), ctx.getDeviceId()))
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
