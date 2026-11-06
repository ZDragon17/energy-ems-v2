package com.energy.alert.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.mapper.AlertRuleMapper;
import com.energy.alert.service.AlertDedupService;
import com.energy.alert.service.AlertSilenceService;
import com.energy.common.context.TenantContext;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 旧单体告警评估引擎（<b>已废弃</b>，生产链路走 {@link ChainAlertEvaluator}）。
 *
 * <p>TelemetryBuffer 只注入 ChainAlertEvaluator，本类已无生产调用方，仅为历史
 * 兼容保留；其「值回落自动恢复/静默」行为已由责任链承接
 * （ThresholdNode.recoverOnMiss + DedupNode 静默前置），勿再在本类叠加新逻辑。</p>
 *
 * @deprecated 责任链版 {@link ChainAlertEvaluator} 是唯一生产评估器
 */
@Deprecated
@Component
@RequiredArgsConstructor
public class AlertEvaluator {

    private static final Logger log = LoggerFactory.getLogger(AlertEvaluator.class);

    private final AlertRuleMapper alertRuleMapper;
    private final AlertRecordMapper alertRecordMapper;
    private final AlertDedupService alertDedupService;
    private final AlertSilenceService alertSilenceService;

    /**
     * 评估一条遥测事件。
     *
     * @param event 遥测事件
     */
    public void evaluate(TelemetryEvent event) {
        if (event == null || event.metric() == null || event.value() == null) {
            return;
        }
        List<AlertRule> rules = alertRuleMapper.selectList(new LambdaQueryWrapper<AlertRule>()
                .eq(AlertRule::getEnabled, 1)
                .eq(AlertRule::getMetric, event.metric())
                .and(w -> w.isNull(AlertRule::getDeviceId)
                        .or().eq(event.deviceId() != null, AlertRule::getDeviceId, event.deviceId()))
                .and(w -> w.isNull(AlertRule::getSiteId)
                        .or().eq(event.siteId() != null, AlertRule::getSiteId, event.siteId())));

        for (AlertRule rule : rules) {
            boolean hit = match(rule, event.value());
            if (!hit) {
                // 值回到阈值内：若该规则存在 active 记录，自动恢复
                alertDedupService.recoverActive(rule.getId(), event.deviceId());
                continue;
            }

            // 1. 静默期内：不产生新告警
            if (alertSilenceService.isSilenced(rule.getId())) {
                log.debug("alert skipped (silenced): ruleId={}", rule.getId());
                continue;
            }

            // 2. 去重：同规则 active 且距上次发生 < 静默窗口 → 抑制
            if (alertDedupService.shouldSuppress(rule.getId(), event.deviceId(),
                    rule.getMetric(), event.value())) {
                continue;
            }

            // 3. 已有 active 记录但已超静默窗口 → 合并刷新 occur_time / value，不新建
            AlertRecord active = alertDedupService.findActive(rule.getId(), event.deviceId());
            if (active != null) {
                alertDedupService.mergeOccurrence(active, event.value());
                continue;
            }

            // 4. 全新告警：落库
            String msg = render(rule, event);
            AlertRecord rec = new AlertRecord();
            rec.setTenantId(currentTenantId());
            rec.setSiteId(event.siteId());
            rec.setDeviceId(event.deviceId());
            rec.setRuleId(rule.getId());
            rec.setLevel(rule.getLevel());
            rec.setMetric(rule.getMetric());
            rec.setValue(event.value());
            rec.setMessage(msg);
            rec.setStatus("active");
            rec.setOccurTime(LocalDateTime.now());
            alertRecordMapper.insert(rec);
            log.warn("alert fired: ruleId={} level={} value={}", rule.getId(), rule.getLevel(), event.value());
        }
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
     * @param rule  规则
     * @param event 事件
     * @return 消息
     */
    private String render(AlertRule rule, TelemetryEvent event) {
        String tpl = rule.getMessageTpl();
        if (tpl == null || tpl.isBlank()) {
            tpl = "告警：{metric}={value} {op} {threshold}";
        }
        return tpl
                .replace("{metric}", String.valueOf(event.metric()))
                .replace("{value}", String.valueOf(event.value()))
                .replace("{threshold}", String.valueOf(rule.getThreshold()))
                .replace("{op}", String.valueOf(rule.getOp()));
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
