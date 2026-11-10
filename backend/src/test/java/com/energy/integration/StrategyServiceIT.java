package com.energy.integration;

import com.energy.ai.strategy.DispatchStrategy;
import com.energy.ai.strategy.StrategyEvaluation;
import com.energy.ai.strategy.StrategyService;
import com.energy.common.exception.BusinessException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.ai.strategy.mapper.StrategyEvaluationMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M4.4 策略服务回归：版本化生命周期 / 灰度 / 退位 / 回滚 / 离线评估。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class StrategyServiceIT extends AbstractIT {

    @Autowired
    private StrategyService strategyService;

    @Autowired
    private DispatchStrategyMapper strategyMapper;

    @Autowired
    private StrategyEvaluationMapper evaluationMapper;

    private static final Long SITE_ID = 2999L; // 隔离站点, 用后清

    /**
     * 生命周期：draft→canary→active（旧 active 退位）→回滚。
     */
    @Test
    void lifecycleCanaryActivateRetireRollback() {
        // v1 走到 active
        DispatchStrategy v1 = strategyService.create(SITE_ID, "谷充峰放v1", "rule",
                "{\"chargeHours\":[0,7],\"dischargeHours\":[9,18]}");
        assertEquals(1, v1.getVersionNo());
        assertThrows(BusinessException.class, () -> strategyService.activate(v1.getId()),
                "draft 不可直接全量");

        strategyService.toCanary(v1.getId(), 30);
        assertEquals("canary", reload(v1.getId()).getStatus());
        assertEquals(30, reload(v1.getId()).getCanaryPct());

        strategyService.activate(v1.getId());
        assertEquals("active", reload(v1.getId()).getStatus());
        assertEquals(strategyService.findActive(SITE_ID).getId(), v1.getId());

        // v2 灰度→全量：v1 自动 retired
        DispatchStrategy v2 = strategyService.create(SITE_ID, "谷充峰放v2", "rule", "{\"tune\":1}");
        assertEquals(2, v2.getVersionNo());
        strategyService.toCanary(v2.getId(), 50);
        strategyService.activate(v2.getId());
        assertEquals("retired", reload(v1.getId()).getStatus(), "旧 active 应自动退位");
        assertEquals(strategyService.findActive(SITE_ID).getId(), v2.getId());

        // 回滚到 v1：v2 退位、v1 复活
        strategyService.rollbackTo(v1.getId());
        assertEquals("active", reload(v1.getId()).getStatus());
        assertEquals("retired", reload(v2.getId()).getStatus());

        // 清理
        strategyMapper.delete(new LambdaQueryWrapper<DispatchStrategy>()
                .eq(DispatchStrategy::getSiteId, SITE_ID));
    }

    /**
     * 灰度分流：同 SN 命中稳定、比例大致符合。
     */
    @Test
    void canaryRoutingDeterministic() {
        int hits = 0;
        for (int i = 0; i < 100; i++) {
            if (strategyService.canaryHit("SN-" + i, 30)) {
                hits++;
            }
        }
        assertTrue(hits > 10 && hits < 50, "100 SN 30% 灰度命中应显著接近 30, 实际 " + hits);
        assertEquals(strategyService.canaryHit("SN-STABLE", 30),
                strategyService.canaryHit("SN-STABLE", 30), "同 SN 命中须稳定");
    }

    /**
     * 离线评估：改善比例计算 + 记录落库。
     */
    @Test
    void offlineEvaluationComputed() {
        DispatchStrategy s = strategyService.create(SITE_ID, "评估标的", "rule", "{}");
        StrategyEvaluation e = strategyService.evaluate(
                s.getId(), null,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 30),
                new BigDecimal("1000.00"), new BigDecimal("1060.00"));
        assertNotNull(e.getId());
        assertEquals(0, e.getImprovementPct().compareTo(new BigDecimal("6.0000")),
                "改善 6% 应精确计算");
        assertEquals(29, e.getSampleDays());

        // 基线非法输入拒绝
        assertThrows(BusinessException.class, () -> strategyService.evaluate(
                s.getId(), null, LocalDate.now(), LocalDate.now(),
                BigDecimal.ZERO, new BigDecimal("10")));
        // 清理
        evaluationMapper.deleteById(e.getId());
        strategyMapper.deleteById(s.getId());
    }

    /**
     * 评估明细随记录一条 INSERT 落库（不再先插后补写）；sampleDays 按调用方给的闭区间天数；
     * 负套利照常落库；最近一次评估可查回（调度去重依据）。
     */
    @Test
    void evaluationWithDetailWrittenAtomically() {
        DispatchStrategy s = strategyService.create(SITE_ID, "明细原子落库", "rule", "{}");
        StrategyEvaluation first = strategyService.evaluate(s.getId(),
                LocalDate.of(2026, 10, 27), LocalDate.of(2026, 11, 2), 7,
                new BigDecimal("849.87"), new BigDecimal("-1391.74"), "{\"inputFingerprint\":\"a\"}");
        StrategyEvaluation second = strategyService.evaluate(s.getId(),
                LocalDate.of(2026, 10, 28), LocalDate.of(2026, 11, 3), 7,
                new BigDecimal("849.87"), new BigDecimal("1045.87"), "{\"inputFingerprint\":\"b\"}");

        StrategyEvaluation stored = evaluationMapper.selectById(first.getId());
        assertEquals("{\"inputFingerprint\":\"a\"}", stored.getDetailJson(), "明细与记录同一条 INSERT 写入");
        assertEquals(7, stored.getSampleDays());
        assertTrue(stored.getImprovementPct().signum() < 0, "负套利照常落库，改善为负");
        assertEquals(second.getId(), strategyService.latestEvaluation(s.getId()).getId());

        // 清理
        evaluationMapper.deleteById(first.getId());
        evaluationMapper.deleteById(second.getId());
        strategyMapper.deleteById(s.getId());
    }

    private DispatchStrategy reload(Long id) {
        return strategyMapper.selectById(id);
    }
}
