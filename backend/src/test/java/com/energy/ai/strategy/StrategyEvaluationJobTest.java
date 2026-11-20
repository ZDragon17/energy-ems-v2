package com.energy.ai.strategy;

import com.energy.ai.service.AiForecastQueryService;
import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.common.observability.BusinessMetrics;
import com.energy.site.entity.Site;
import com.energy.tariff.entity.TariffTouPeriod;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link StrategyEvaluationJob} 单测：原子落库、输入未变化去重、负套利照常落库、
 * 不可按时段执行的目标跳过、基线选择与评估窗口天数。
 *
 * <p>电价：0–3 点 0.30、10–13 点 1.10、其余 0.70；储能 100 kW / 2h / η=0.85。
 * 期望值与 {@link StrategyArbitrageEstimatorTest} 同一手算口径：
 * 谷充峰放（0–3 充、10–13 放）日 149.41 → 7 天 1045.87；
 * 标准套利模式默认时段（0–7 充、9/10/11/14–18 放）日 121.41 → 7 天 849.87；
 * 峰充谷放日 −198.82 → 7 天 −1391.74。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StrategyEvaluationJobTest {

    private static final Long SITE = 7L;
    private static final StrategyEvaluationJob.EvalWindow WINDOW =
            StrategyEvaluationJob.EvalWindow.endingYesterday(LocalDate.of(2026, 11, 3), 7);

    private static final Map<String, Object> VALLEY_PEAK = Map.of(
            "chargeHours", List.of(0, 1, 2, 3), "dischargeHours", List.of(10, 11, 12, 13));
    private static final Map<String, Object> REVERSED = Map.of(
            "chargeHours", List.of(10, 11, 12, 13), "dischargeHours", List.of(0, 1, 2, 3));
    /** V14 标准套利模式 params_schema */
    private static final Map<String, Object> STANDARD = Map.of(
            "chargeHours", List.of(0, 1, 2, 3, 4, 5, 6, 7), "chargePct", 80,
            "dischargeHours", List.of(9, 10, 11, 14, 15, 16, 17, 18), "dischargePct", 70);

    @Mock
    private DispatchStrategyMapper strategyMapper;

    @Mock
    private StrategyService strategyService;

    @Mock
    private StrategyExecuteService executeService;

    @Mock
    private AiForecastQueryService forecastQuery;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private StrategyEvaluationJob job;

    @BeforeEach
    void setUp() {
        job = new StrategyEvaluationJob(strategyMapper, strategyService, executeService, forecastQuery,
                new StrategyArbitrageEstimator(2, 0.85), new BusinessMetrics(registry), objectMapper,
                new com.energy.common.support.LeaseLock(null));
        Site site = new Site();
        site.setId(SITE);
        when(forecastQuery.mustGetSite(SITE)).thenReturn(site);
        when(forecastQuery.storagePowerKw(any())).thenReturn(new BigDecimal("100"));
        when(forecastQuery.effectiveTouPeriods(SITE)).thenReturn(tou("0.30", "1.10", "0.70"));
        when(strategyService.evaluate(anyLong(), any(), any(), anyInt(), any(), any(), any()))
                .thenAnswer(inv -> new StrategyEvaluation());
    }

    private static List<TariffTouPeriod> tou(String valley, String peak, String flat) {
        return List.of(
                period("valley", "00:00", "04:00", valley),
                period("flat", "04:00", "10:00", flat),
                period("peak", "10:00", "14:00", peak),
                period("flat", "14:00", "00:00", flat));
    }

    private static TariffTouPeriod period(String type, String start, String end, String price) {
        TariffTouPeriod p = new TariffTouPeriod();
        p.setPeriodType(type);
        p.setStartTime(LocalTime.parse(start));
        p.setEndTime(LocalTime.parse(end));
        p.setPrice(new BigDecimal(price));
        return p;
    }

    private static DispatchStrategy strategy(long id, String status, int versionNo) {
        DispatchStrategy s = new DispatchStrategy();
        s.setId(id);
        s.setSiteId(SITE);
        s.setStatus(status);
        s.setVersionNo(versionNo);
        s.setStrategyType("rule");
        s.setParamsJson("{\"mode\":\"STANDARD_ARBITRAGE\"}");
        return s;
    }

    /** 站点现行 active（可为 null）+ 最新 canary（可为 null）及其执行视角参数 */
    private void given(DispatchStrategy active, Map<String, Object> activeParams,
                       DispatchStrategy canary, Map<String, Object> canaryParams) {
        when(strategyService.findActive(SITE)).thenReturn(active);
        when(strategyMapper.selectList(any())).thenReturn(canary == null ? List.of() : List.of(canary));
        if (active != null) {
            when(executeService.executable(active)).thenReturn(activeParams == null ? null
                    : new StrategyExecuteService.Executable("STANDARD_ARBITRAGE", activeParams));
        }
        if (canary != null) {
            when(executeService.executable(canary))
                    .thenReturn(new StrategyExecuteService.Executable("STANDARD_ARBITRAGE", canaryParams));
        }
    }

    private double skipped(String reason) {
        Counter c = registry.find(BusinessMetrics.STRATEGY_EVAL_SKIPPED).tag("reason", reason).counter();
        return c == null ? 0 : c.count();
    }

    private String capturedDetail(int times) {
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(strategyService, times(times)).evaluate(anyLong(), any(), any(), anyInt(), any(), any(),
                detail.capture());
        return detail.getValue();
    }

    @org.junit.jupiter.api.AfterEach
    void clearThreadState() {
        org.slf4j.MDC.clear();
        com.energy.common.context.TenantContext.clear();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {400, 422, 500})
    void onlyKnownMissingTariffConfigurationIsSkipped(int code) {
        given(strategy(11, "active", 1), VALLEY_PEAK, null, null);
        var failure = new com.energy.common.exception.BusinessException(code, "tariff failure");
        when(forecastQuery.effectiveTouPeriods(SITE)).thenThrow(failure);
        if (code == 500) {
            org.junit.jupiter.api.Assertions.assertSame(failure, org.junit.jupiter.api.Assertions.assertThrows(
                    com.energy.common.exception.BusinessException.class, () -> job.evaluateSite(SITE, WINDOW)));
            assertEquals(0, skipped("no-scheme"));
        } else {
            assertFalse(job.evaluateSite(SITE, WINDOW));
            assertEquals(1, skipped("no-scheme"));
        }
    }

    @Test
    void sqlTariffFailureAndServerStorageFailureAreNeverMisreportedAsMissingConfiguration() {
        given(strategy(11, "active", 1), VALLEY_PEAK, null, null);
        var sql = new org.springframework.dao.QueryTimeoutException("SQL timed out");
        when(forecastQuery.effectiveTouPeriods(SITE)).thenThrow(sql);
        org.junit.jupiter.api.Assertions.assertSame(sql, org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.dao.QueryTimeoutException.class, () -> job.evaluateSite(SITE, WINDOW)));
        org.mockito.Mockito.doReturn(tou("0.30", "1.10", "0.70")).when(forecastQuery).effectiveTouPeriods(SITE);
        var server = new com.energy.common.exception.BusinessException(500, "storage database failed");
        when(forecastQuery.storagePowerKw(any())).thenThrow(server);
        org.junit.jupiter.api.Assertions.assertSame(server, org.junit.jupiter.api.Assertions.assertThrows(
                com.energy.common.exception.BusinessException.class, () -> job.evaluateSite(SITE, WINDOW)));
        org.mockito.Mockito.doThrow(new com.energy.common.exception.BusinessException(422, "no storage"))
                .when(forecastQuery).storagePowerKw(any());
        assertFalse(job.evaluateSite(SITE, WINDOW));
        assertEquals(0, skipped("no-scheme"));
        assertEquals(1, skipped("no-storage"));
    }

    @Test
    void queryFailureAndEmptyRunHaveDistinctIdsAtPrequeryAndRestoreCallerTrace() {
        enableScheduledEntry();
        var caller = Map.of("traceId", "outer-observation", "tenantId", "stale", "path", "/api/original");
        org.slf4j.MDC.setContextMap(caller);
        com.energy.common.context.TenantContext.setTenantId(999L);
        var ids = new java.util.ArrayList<String>();
        var failure = new org.springframework.dao.QueryTimeoutException("site query timed out");
        when(strategyMapper.selectList(any())).thenAnswer(inv -> {
            assertEquals("outer-observation", org.slf4j.MDC.get("traceId"));
            assertEquals("strategy.evaluation", org.slf4j.MDC.get("task"));
            org.junit.jupiter.api.Assertions.assertNull(com.energy.common.context.TenantContext.getTenantId());
            org.junit.jupiter.api.Assertions.assertNull(org.slf4j.MDC.get("tenantId"));
            ids.add(org.slf4j.MDC.get("runId"));
            if (ids.size() == 1) throw failure;
            return List.of();
        });
        try (var logs = new com.energy.common.logging.CapturedLogs(StrategyEvaluationJob.class)) {
            job.evaluateAll();
            assertEquals(caller, org.slf4j.MDC.getCopyOfContextMap());
            job.evaluateAll();
            assertEquals(2, ids.size());
            assertTrue(ids.stream().allMatch(id -> id.matches("[0-9a-f]{32}")));
            org.junit.jupiter.api.Assertions.assertNotEquals(ids.get(0), ids.get(1));
            var failed = logs.single("event=strategy.evaluation.query.failed");
            assertEquals(ch.qos.logback.classic.Level.ERROR, failed.getLevel());
            org.junit.jupiter.api.Assertions.assertNotNull(failed.getThrowableProxy());
            assertEquals(ids.get(0), failed.getMDCPropertyMap().get("runId"));
            var summary = logs.single("event=strategy.evaluation.completed");
            assertTrue(summary.getFormattedMessage().contains("sites=0 evaluated=0 failed=0"));
            assertEquals(ids.get(1), summary.getMDCPropertyMap().get("runId"));
        }
        assertEquals(caller, org.slf4j.MDC.getCopyOfContextMap());
    }

    @Test
    void oneSiteFailureDoesNotPreventNextAndSummaryKeepsSameRunIdentity() {
        enableScheduledEntry();
        DispatchStrategy first = strategy(11, "active", 1);
        DispatchStrategy second = strategy(12, "active", 1);
        second.setSiteId(8L);
        when(strategyMapper.selectList(any())).thenReturn(List.of(first, second));
        var siteFailure = new IllegalStateException("site failed");
        when(strategyService.findActive(7L)).thenAnswer(inv -> {
            com.energy.common.context.TenantContext.setTenantId(99L);
            com.energy.common.context.TenantContext.setUserId(88L);
            org.slf4j.MDC.put("tenantId", "99");
            org.slf4j.MDC.put("userId", "88");
            throw siteFailure;
        });
        var localJob = org.mockito.Mockito.spy(job);
        org.mockito.Mockito.doAnswer(inv -> {
            org.junit.jupiter.api.Assertions.assertNull(com.energy.common.context.TenantContext.getTenantId());
            org.junit.jupiter.api.Assertions.assertNull(com.energy.common.context.TenantContext.getUserId());
            org.junit.jupiter.api.Assertions.assertNull(org.slf4j.MDC.get("tenantId"));
            org.junit.jupiter.api.Assertions.assertNull(org.slf4j.MDC.get("userId"));
            return true;
        }).when(localJob).evaluateSite(eq(8L), any());
        try (var logs = new com.energy.common.logging.CapturedLogs(StrategyEvaluationJob.class)) {
            localJob.evaluateAll();
            verify(localJob).evaluateSite(eq(8L), any());
            var failed = logs.single("event=strategy.evaluation.site.failed");
            assertEquals(ch.qos.logback.classic.Level.ERROR, failed.getLevel());
            org.junit.jupiter.api.Assertions.assertNotNull(failed.getThrowableProxy());
            var summary = logs.single("event=strategy.evaluation.completed");
            assertTrue(summary.getFormattedMessage().contains("sites=2 evaluated=1 failed=1"));
            assertEquals(failed.getMDCPropertyMap().get("runId"), summary.getMDCPropertyMap().get("runId"));
        }
    }

    private void enableScheduledEntry() {
        org.springframework.test.util.ReflectionTestUtils.setField(job, "evalEnabled", true);
        org.springframework.test.util.ReflectionTestUtils.setField(job, "evalWindowDays", 7);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                DispatchStrategy.class);
    }

    @Test
    @DisplayName("首次评估：明细与输入指纹随记录一条 INSERT 写入，窗口为截至昨日的 7 个自然日")
    void firstEvaluationWritesDetailAtomically() throws Exception {
        given(strategy(11, "active", 1), STANDARD, strategy(12, "canary", 2), VALLEY_PEAK);

        assertTrue(job.evaluateSite(SITE, WINDOW));

        verify(strategyService).evaluate(eq(12L), eq(LocalDate.of(2026, 10, 27)), eq(LocalDate.of(2026, 11, 2)),
                eq(7), eq(new BigDecimal("849.87")), eq(new BigDecimal("1045.87")), any());
        JsonNode detail = objectMapper.readTree(capturedDetail(1));
        assertEquals(64, detail.get("inputFingerprint").asText().length());
        assertEquals(StrategyEvaluationJob.MODEL, detail.at("/inputs/model").asText());
        assertEquals(11, detail.at("/inputs/baselineStrategyId").asLong(), "canary 对照现行 active");
        assertEquals("STANDARD_ARBITRAGE", detail.at("/inputs/targetMode").asText());
        assertEquals(7, detail.at("/inputs/sampleDays").asInt());
        assertEquals(24, detail.at("/inputs/hourlyPrices").size());
        assertEquals(0, new BigDecimal("149.41").compareTo(
                detail.at("/targetResult/dailyArbitrage").decimalValue()));
        assertEquals(1.0, registry.get(BusinessMetrics.STRATEGY_EVALUATED).counter().count());
    }

    @Test
    @DisplayName("输入未变化：指纹与最近一次评估相同则跳过（窗口顺延不算变化）；储能功率变了就重评")
    void unchangedInputsSkipped() {
        given(strategy(11, "active", 1), STANDARD, strategy(12, "canary", 2), VALLEY_PEAK);
        assertTrue(job.evaluateSite(SITE, WINDOW));
        StrategyEvaluation last = new StrategyEvaluation();
        last.setDetailJson(capturedDetail(1));
        when(strategyService.latestEvaluation(12L)).thenReturn(last);

        StrategyEvaluationJob.EvalWindow nextDay =
                StrategyEvaluationJob.EvalWindow.endingYesterday(LocalDate.of(2026, 11, 4), 7);
        assertFalse(job.evaluateSite(SITE, nextDay));
        assertEquals(1.0, skipped("unchanged"));
        verify(strategyService, times(1)).evaluate(anyLong(), any(), any(), anyInt(), any(), any(), any());

        when(forecastQuery.storagePowerKw(any())).thenReturn(new BigDecimal("120"));
        assertTrue(job.evaluateSite(SITE, nextDay));
        verify(strategyService, times(2)).evaluate(anyLong(), any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("配置改动但截断后估算相同（比例 150→100）：指纹含原始配置，照样重评不漏判")
    void configuredChangeDetectedEvenIfClampedSame() {
        DispatchStrategy active = strategy(11, "active", 1);
        given(active, Map.of("chargeHours", List.of(0, 1, 2, 3), "dischargeHours", List.of(10, 11, 12, 13),
                "chargePct", 150), null, null);
        assertTrue(job.evaluateSite(SITE, WINDOW));
        StrategyEvaluation last = new StrategyEvaluation();
        last.setDetailJson(capturedDetail(1));
        when(strategyService.latestEvaluation(11L)).thenReturn(last);

        when(executeService.executable(active)).thenReturn(new StrategyExecuteService.Executable("STANDARD_ARBITRAGE",
                Map.of("chargeHours", List.of(0, 1, 2, 3), "dischargeHours", List.of(10, 11, 12, 13),
                        "chargePct", 100)));
        assertTrue(job.evaluateSite(SITE, WINDOW), "原始配置变了就重评");
        verify(strategyService, times(2)).evaluate(anyLong(), any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("时段配反的 canary：照常落库为负套利（不再被当作无套利跳过）")
    void reversedCanaryRecordedAsLoss() {
        given(strategy(11, "active", 1), STANDARD, strategy(12, "canary", 2), REVERSED);

        assertTrue(job.evaluateSite(SITE, WINDOW));

        verify(strategyService).evaluate(eq(12L), any(), any(), eq(7), eq(new BigDecimal("849.87")),
                eq(new BigDecimal("-1391.74")), any());
    }

    @Test
    @DisplayName("canary 存在但现行 active 不按时段执行：基线退回内置（TOU 谷段充、峰段放）")
    void builtinBaselineWhenActiveNotExecutable() throws Exception {
        given(strategy(11, "active", 1), Map.of("minSocPct", 50), strategy(12, "canary", 2), STANDARD);

        assertTrue(job.evaluateSite(SITE, WINDOW));

        verify(strategyService).evaluate(eq(12L), any(), any(), eq(7), eq(new BigDecimal("1045.87")),
                eq(new BigDecimal("849.87")), any());
        JsonNode detail = objectMapper.readTree(capturedDetail(1));
        assertEquals(StrategyEvaluationJob.BUILTIN_BASELINE, detail.at("/inputs/baselineStrategyId").asText());
        assertEquals("[0,1,2,3]", detail.at("/inputs/baselineParams/chargeHours").toString());
    }

    @Test
    @DisplayName("执行引擎不会按时段执行的目标（无时段参数的模式 / RL、缺模式等不可执行）：跳过 no-params")
    void targetWithoutActionHoursSkipped() {
        DispatchStrategy active = strategy(11, "active", 1);
        given(active, Map.of("maxPowerPct", 60), null, null);
        assertFalse(job.evaluateSite(SITE, WINDOW));

        when(executeService.executable(active)).thenReturn(null);
        assertFalse(job.evaluateSite(SITE, WINDOW));

        assertEquals(2.0, skipped("no-params"));
        verify(strategyService, never()).evaluate(anyLong(), any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("单一电价：内置基线无正套利，改善比例无意义，跳过 no-arbitrage")
    void flatTariffSkippedForNoBaselineArbitrage() {
        given(strategy(11, "active", 1), VALLEY_PEAK, null, null);
        when(forecastQuery.effectiveTouPeriods(SITE)).thenReturn(tou("0.70", "0.70", "0.70"));

        assertFalse(job.evaluateSite(SITE, WINDOW));

        assertEquals(1.0, skipped("no-arbitrage"));
        verify(strategyService, never()).evaluate(anyLong(), any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("评估窗口：截至昨日的闭区间恰 N 天，sampleDays 与金额天数一致（N<1 按 1）")
    void windowSpansExactlyNDays() {
        StrategyEvaluationJob.EvalWindow w =
                StrategyEvaluationJob.EvalWindow.endingYesterday(LocalDate.of(2026, 11, 3), 7);
        assertEquals(LocalDate.of(2026, 10, 27), w.start());
        assertEquals(LocalDate.of(2026, 11, 2), w.end());
        assertEquals(7, w.days());

        StrategyEvaluationJob.EvalWindow one =
                StrategyEvaluationJob.EvalWindow.endingYesterday(LocalDate.of(2026, 11, 3), 0);
        assertEquals(one.start(), one.end());
        assertEquals(1, one.days());
    }
}
