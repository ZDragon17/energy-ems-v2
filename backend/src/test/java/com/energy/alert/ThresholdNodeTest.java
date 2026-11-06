package com.energy.alert;

import com.energy.alert.entity.AlertRule;
import com.energy.alert.lf.AlertContext;
import com.energy.alert.lf.ThresholdNode;
import com.energy.alert.mapper.AlertRuleMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link ThresholdNode} 匹配顺序单元测试（命中即停，顺序决定哪条规则生效）。
 *
 * <p>纯 Mockito，不连数据库；mock {@link AlertRuleMapper} 返回乱序规则。
 * 覆盖：站点规则优先于「全部站点」兜底（即使兜底 sort 更小）；无站点规则时落到兜底；
 * 同范围按 sort 升序，sort 相同按 id 倒序；站点规则阈值不满足时继续落到兜底；其他租户的规则不参与匹配。</p>
 */
@ExtendWith(MockitoExtension.class)
class ThresholdNodeTest {

    @Mock
    private AlertRuleMapper alertRuleMapper;

    @Mock
    private com.energy.alert.service.AlertDedupService alertDedupService;

    @InjectMocks
    private ThresholdNode thresholdNode;

    @Test
    @DisplayName("站点规则优先于「全部站点」兜底规则，即使兜底规则 sort 更小")
    void siteRuleBeatsGlobalFallback() {
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(
                rule(1L, null, 0),
                rule(2L, 10L, 5)));

        AlertContext ctx = ctx(10L);
        assertTrue(thresholdNode.shouldRun(ctx));
        assertEquals(2L, ctx.getRuleId());
    }

    @Test
    @DisplayName("站点无专属规则时落到「全部站点」兜底规则")
    void fallsBackToGlobalWhenNoSiteRule() {
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(
                rule(2L, 10L, 0),
                rule(1L, null, 3)));

        AlertContext ctx = ctx(20L);
        assertTrue(thresholdNode.shouldRun(ctx));
        assertEquals(1L, ctx.getRuleId());
    }

    @Test
    @DisplayName("同一范围内 sort 小者先命中；sort 相同按 id 倒序")
    void sortAscThenIdDescWithinScope() {
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(
                rule(3L, 10L, 2),
                rule(4L, 10L, 1),
                rule(5L, 10L, 1)));

        AlertContext ctx = ctx(10L);
        assertTrue(thresholdNode.shouldRun(ctx));
        assertEquals(5L, ctx.getRuleId());
    }

    @Test
    @DisplayName("站点规则范围命中但阈值不满足时，继续落到「全部站点」兜底规则")
    void fallsThroughToGlobalWhenSiteThresholdNotMet() {
        AlertRule strictSite = rule(2L, 10L, 0);
        strictSite.setThreshold(new BigDecimal("60"));
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(strictSite, rule(1L, null, 5)));

        AlertContext ctx = ctx(10L);
        assertTrue(thresholdNode.shouldRun(ctx));
        assertEquals(1L, ctx.getRuleId());
    }

    @Test
    @DisplayName("租户隔离：其他租户的规则即使 sort 更小也不参与匹配")
    void otherTenantRulesNeverMatch() {
        AlertRule foreign = rule(9L, null, 0);
        foreign.setTenantId(2L);
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(foreign, rule(1L, null, 5)));

        AlertContext ctx = ctx(10L);
        assertTrue(thresholdNode.shouldRun(ctx));
        assertEquals(1L, ctx.getRuleId());
    }

    @Test
    @DisplayName("值回落未命中路径：按 scope 内启用规则批量恢复 active 告警（recoverForRules）")
    void missPathRecoversActiveAlertsForScopedRules() {
        // 规则 1（全部站点兜底）与规则 2（站点 10）都在 scope 内；规则 9 属其他租户不在 scope
        AlertRule foreign = rule(9L, 10L, 0);
        foreign.setTenantId(2L);
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(foreign, rule(1L, null, 5), rule(2L, 10L, 3)));
        // ctx 值 30 < 45：全部规则未命中
        AlertContext ctx = ctx(10L);
        ctx.setValue(new BigDecimal("30"));

        assertFalse(thresholdNode.shouldRun(ctx));
        // 只按 scope 内规则恢复（不含他租户规则 9）；rulesFor 已按 MATCH_ORDER 排序：
        // 站点规则 2 优先于「全部站点」兜底 1
        org.mockito.ArgumentCaptor<List<Long>> idsCaptor = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(alertDedupService).recoverForRules(idsCaptor.capture(), org.mockito.Mockito.eq(100L));
        org.junit.jupiter.api.Assertions.assertEquals(List.of(2L, 1L), idsCaptor.getValue());
    }

    @Test
    @DisplayName("恢复失败不阻断链路：recoverForRules 抛异常时 shouldRun 仍返回 false")
    void recoveryFailureDoesNotBreakChain() {
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(rule(1L, null, 5)));
        when(alertDedupService.recoverForRules(any(), org.mockito.ArgumentMatchers.anyLong()))
                .thenThrow(new RuntimeException("db down"));

        AlertContext ctx = ctx(10L);
        ctx.setValue(new BigDecimal("30"));
        assertFalse(thresholdNode.shouldRun(ctx));
    }

    @Test
    @DisplayName("命中路径不触发恢复")
    void hitPathDoesNotRecover() {
        when(alertRuleMapper.selectList(any())).thenReturn(List.of(rule(1L, null, 5)));

        AlertContext ctx = ctx(10L);
        assertTrue(thresholdNode.shouldRun(ctx));
        org.mockito.Mockito.verify(alertDedupService, org.mockito.Mockito.never())
                .recoverForRules(any(), org.mockito.ArgumentMatchers.anyLong());
    }

    /** 租户 1 下温度 > 45 的启用规则；siteId=null 表示「全部站点」 */
    private static AlertRule rule(Long id, Long siteId, int sort) {
        AlertRule r = new AlertRule();
        r.setId(id);
        r.setTenantId(1L);
        r.setSiteId(siteId);
        r.setSort(sort);
        r.setMetric("temperature");
        r.setOp("gt");
        r.setThreshold(new BigDecimal("45"));
        r.setLevel("urgent");
        r.setEnabled(1);
        return r;
    }

    /** 租户 1、站点 siteId 下设备 100 上报温度 50（命中全部规则） */
    private static AlertContext ctx(Long siteId) {
        AlertContext c = new AlertContext();
        c.setTenantId(1L);
        c.setSiteId(siteId);
        c.setDeviceId(100L);
        c.setMetric("temperature");
        c.setValue(new BigDecimal("50"));
        return c;
    }
}
