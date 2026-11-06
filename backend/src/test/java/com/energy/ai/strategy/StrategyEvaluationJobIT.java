package com.energy.ai.strategy;

import com.energy.integration.AbstractIT;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 策略离线评估调度端到端（真实 PG + Spring 装配）：策略只带 {mode} 时按模式字典默认时段评估（与执行引擎同口径），
 * 站点生效费率方案 → 逐小时电价 → SOC 仿真 → 评估与明细一条 INSERT；输入未变化第二次跳过。
 *
 * <p>电价 0–4 点 0.30、10–14 点 1.10、其余 0.70，储能 100 kW / 2h / η=0.85：标准套利模式（V14 字典：0–7 充、
 * 9/10/11/14–18 放、80%/70%）日 121.41 → 7 天 849.87；内置基线（谷 0–3 充、峰 10–13 放）7 天 1045.87。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class StrategyEvaluationJobIT extends AbstractIT {

    private static final long SITE_ID = 9601L;
    private static final long SCHEME_ID = 9601L;

    @Autowired
    private StrategyEvaluationJob job;

    @Autowired
    private StrategyService strategyService;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted, storage_power_kw) "
                + "VALUES (?, 1, '评估测试站点', 'factory', 1, 0, 100)", SITE_ID);
        jdbcTemplate.update("INSERT INTO tariff_scheme (id, tenant_id, site_id, name, mode, effective_date) "
                + "VALUES (?, 1, ?, '评估测试分时', 'tou', DATE '2020-01-01')", SCHEME_ID, SITE_ID);
        jdbcTemplate.update("INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                        + "(?, 'valley', '00:00', '04:00', 0.30), (?, 'flat', '04:00', '10:00', 0.70), "
                        + "(?, 'peak', '10:00', '14:00', 1.10), (?, 'flat', '14:00', '00:00', 0.70)",
                SCHEME_ID, SCHEME_ID, SCHEME_ID, SCHEME_ID);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM strategy_evaluation WHERE strategy_id IN "
                + "(SELECT id FROM dispatch_strategy WHERE site_id = ?)", SITE_ID);
        jdbcTemplate.update("DELETE FROM dispatch_strategy WHERE site_id = ?", SITE_ID);
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id = ?", SCHEME_ID);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id = ?", SCHEME_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);
    }

    @Test
    void evaluatesModeDefaultsOnceAndSkipsUnchangedInputs() throws Exception {
        // 与界面下发同形态：params_json 只带 mode/deviceId，时段来自模式字典
        DispatchStrategy s = strategyService.create(SITE_ID, "标准套利", "rule",
                "{\"mode\":\"STANDARD_ARBITRAGE\",\"deviceId\":1}");
        strategyService.toCanary(s.getId(), 99);
        strategyService.activate(s.getId());
        StrategyEvaluationJob.EvalWindow window =
                StrategyEvaluationJob.EvalWindow.endingYesterday(LocalDate.of(2026, 11, 3), 7);

        assertTrue(job.evaluateSite(SITE_ID, window), "首次评估应落库");

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM strategy_evaluation WHERE strategy_id = ?", s.getId());
        assertEquals(1, rows.size());
        Map<String, Object> row = rows.get(0);
        assertEquals(0, new BigDecimal("1045.87").compareTo((BigDecimal) row.get("baseline_arbitrage")), "内置基线");
        assertEquals(0, new BigDecimal("849.87").compareTo((BigDecimal) row.get("strategy_arbitrage")), "模式默认时段");
        assertEquals(0, new BigDecimal("-18.7400").compareTo((BigDecimal) row.get("improvement_pct")));
        assertEquals(7, ((Number) row.get("sample_days")).intValue());
        assertEquals(java.sql.Date.valueOf("2026-10-27"), row.get("eval_window_start"));
        assertEquals(java.sql.Date.valueOf("2026-11-02"), row.get("eval_window_end"));
        JsonNode detail = objectMapper.readTree((String) row.get("detail_json"));
        assertEquals("[0,1,2,3,4,5,6,7]", detail.at("/inputs/targetParams/chargeHours").toString(),
                "时段取自模式字典默认参数（与执行引擎同口径）");
        assertEquals(StrategyEvaluationJob.BUILTIN_BASELINE, detail.at("/inputs/baselineStrategyId").asText());
        assertEquals(64, detail.get("inputFingerprint").asText().length());

        StrategyEvaluationJob.EvalWindow nextDay =
                StrategyEvaluationJob.EvalWindow.endingYesterday(LocalDate.of(2026, 11, 4), 7);
        assertFalse(job.evaluateSite(SITE_ID, nextDay), "输入未变化应跳过");
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM strategy_evaluation WHERE strategy_id = ?", Integer.class, s.getId()));
    }
}
