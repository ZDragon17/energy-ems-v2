package com.energy.ai.strategy;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.ai.service.AiForecastQueryService;
import com.energy.ai.service.DispatchOptimizer;
import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.observability.LogContext;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffTouPeriod;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 策略离线评估调度（M4.4 AI 闭环：评估调度 + 离线收益报告）。
 *
 * <p>每日定时（默认 01:30，避开账单/冲刷高峰）为每个有策略的站点评估一次：目标 = 最新 canary
 * （无 canary 时评估 active）；基线 = 同站现行 active（目标即 active、站点无 active 或 active 不按时段执行时，
 * 用内置基线「TOU 谷段充、峰段放、默认 80%/70%」对照）。目标与 active 都取执行引擎口径的参数
 * （模式默认参数 ← 策略参数覆盖），收益由 {@link StrategyArbitrageEstimator} 按逐小时电价做 SOC 仿真估算。</p>
 *
 * <p>落库规则：明细随评估记录一条 INSERT 原子写入；估算输入（动作参数、电价、储能、天数、模型版本）的指纹
 * 与该策略最近一次评估相同时跳过（reason=unchanged），不每天重复落同一结果。目标套利可为负
 * （如时段配反）照常落库；基线套利非正时改善比例无意义，跳过（reason=no-arbitrage）。</p>
 *
 * <p><b>副作用边界</b>：只读费率分时电价/储能额定功率/策略参数（不读遥测）+ 追加 strategy_evaluation，
 * 不下发任何设备指令（与 execute-enabled 开关正交）。口径为估算、非财务结算，假设写入 detailJson。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StrategyEvaluationJob {

    /** 默认每日 01:30 评估（UTC+8 本地时间由调度器时区决定） */
    public static final String CRON_DEFAULT = "0 30 1 * * ?";

    /** 估算模型版本：口径变化时递增，指纹随之变化，旧口径的结果会被重评 */
    static final String MODEL = "hourly-soc-v1";

    /** 内置基线标识（detailJson.inputs.baselineStrategyId） */
    static final String BUILTIN_BASELINE = "builtin-tou";

    private final DispatchStrategyMapper strategyMapper;
    private final StrategyService strategyService;
    private final StrategyExecuteService executeService;
    private final AiForecastQueryService forecastQuery;
    private final StrategyArbitrageEstimator estimator;
    private final BusinessMetrics metrics;
    private final ObjectMapper objectMapper;
    private final com.energy.common.support.LeaseLock leaseLock;

    @Value("${energy.strategy.eval-enabled:true}")
    private boolean evalEnabled;

    /** 评估窗口天数（截至昨日的最近 N 个自然日） */
    @Value("${energy.strategy.eval-window-days:7}")
    private int evalWindowDays;

    /**
     * 定时入口：遍历全部有策略的站点，逐个评估；单站失败不中断其余站点。
     * 多实例（v4.1 §2）：LeaseLock fail-open——Redis 故障时双跑的重复评估行
     * 属部署残余（无唯一约束），follow-up 加指纹唯一索引。
     */
    @Scheduled(cron = "${energy.strategy.eval-cron:" + CRON_DEFAULT + "}")
    public void evaluateAll() {
        if (!evalEnabled) {
            return;
        }
        leaseLock.tryWithLease("energy:lease:strategy-evaluation",
                java.time.Duration.ofMinutes(30), this::evaluateAllUnderLease);
    }

    private void evaluateAllUnderLease() {
        com.energy.common.context.TenantContext.clear();
        try (LogContext ignored = LogContext.task("strategy.evaluation")) {
            evaluateAllInScope();
        } finally {
            com.energy.common.context.TenantContext.clear();
        }
    }

    private void evaluateAllInScope() {
        List<Long> siteIds;
        try {
            siteIds = strategyMapper.selectList(new LambdaQueryWrapper<DispatchStrategy>()
                        .select(DispatchStrategy::getSiteId)
                        .in(DispatchStrategy::getStatus, "canary", "active"))
                .stream().map(DispatchStrategy::getSiteId).distinct().toList();
        } catch (Exception e) {
            log.error("event=strategy.evaluation.query.failed", e);
            return;
        }
        if (siteIds.isEmpty()) {
            log.info("event=strategy.evaluation.completed sites=0 evaluated=0 failed=0");
            return;
        }
        EvalWindow window = EvalWindow.endingYesterday(LocalDate.now(), evalWindowDays);
        int evaluated = 0;
        int failed = 0;
        for (Long siteId : siteIds) {
            try {
                if (evaluateSite(siteId, window)) {
                    evaluated++;
                }
            } catch (Exception e) {
                failed++;
                log.error("event=strategy.evaluation.site.failed siteId={} window=[{},{}]", siteId, window.start(), window.end(), e);
            } finally {
                com.energy.common.context.TenantContext.clear();
                org.slf4j.MDC.remove("tenantId");
                org.slf4j.MDC.remove("userId");
            }
        }
        log.info("event=strategy.evaluation.completed sites={} evaluated={} failed={}", siteIds.size(), evaluated, failed);
    }

    /**
     * 单站点评估：目标（canary 优先）vs 基线（可按时段执行的 active，否则内置基线）。
     *
     * @return true 已落评估记录；false 条件不足或输入未变化跳过
     */
    boolean evaluateSite(Long siteId, EvalWindow window) {
        DispatchStrategy active = strategyService.findActive(siteId);
        DispatchStrategy canary = latestCanary(siteId);
        DispatchStrategy target = canary != null ? canary : active;
        if (target == null) {
            metrics.strategyEvalSkipped("no-strategy");
            log.debug("策略评估跳过（站点无策略）, siteId={}", siteId);
            return false;
        }
        StrategyExecuteService.Executable targetExec = executeService.executable(target);
        if (targetExec == null || !StrategyArbitrageEstimator.hasActionHours(targetExec.params())) {
            metrics.strategyEvalSkipped("no-params");
            log.info("策略评估跳过（执行引擎不会按时段执行：RL/缺模式/模式停用/无时段参数）, siteId={}, strategyId={}",
                    siteId, target.getId());
            return false;
        }
        DispatchOptimizer.TouWindow tou;
        List<BigDecimal> prices;
        try {
            List<TariffTouPeriod> periods = forecastQuery.effectiveTouPeriods(siteId);
            tou = DispatchOptimizer.resolveWindow(periods);
            prices = DispatchOptimizer.hourlyPrices(periods);
        } catch (BusinessException e) {
            if (e.getCode() != 400 && e.getCode() != 422) {
                throw e;
            }
            metrics.strategyEvalSkipped("no-scheme");
            log.warn("策略评估跳过（无生效费率方案或时段不可用）, siteId={}, reason={}", siteId, e.getMessage());
            return false;
        }
        BigDecimal batteryKw;
        try {
            batteryKw = forecastQuery.storagePowerKw(forecastQuery.mustGetSite(siteId));
        } catch (BusinessException e) {
            if (e.getCode() != 422) {
                throw e;
            }
            metrics.strategyEvalSkipped("no-storage");
            log.warn("策略评估跳过（未配置储能功率）, siteId={}, reason={}", siteId, e.getMessage());
            return false;
        }

        // 基线：目标是 canary 且现行 active 会按时段执行时用 active；否则用内置基线
        StrategyExecuteService.Executable activeExec =
                canary != null && active != null ? executeService.executable(active) : null;
        boolean activeBaseline = activeExec != null
                && StrategyArbitrageEstimator.hasActionHours(activeExec.params());
        Map<String, Object> baselineParams = activeBaseline ? activeExec.params()
                : Map.of("chargeHours", tou.valleyHours(), "dischargeHours", tou.peakHours());
        Object baselineId = activeBaseline ? active.getId() : BUILTIN_BASELINE;

        int days = window.days();
        StrategyArbitrageEstimator.Estimate targetEst =
                estimator.estimate(batteryKw, prices, targetExec.params(), days);
        StrategyArbitrageEstimator.Estimate baselineEst =
                estimator.estimate(batteryKw, prices, baselineParams, days);
        if (baselineEst.windowArbitrage().signum() <= 0) {
            metrics.strategyEvalSkipped("no-arbitrage");
            log.info("策略评估跳过（基线无正套利，改善比例无意义）, siteId={}, targetId={}, baseline={}, baselineArbitrage={}",
                    siteId, target.getId(), baselineId, baselineEst.windowArbitrage());
            return false;
        }

        Map<String, Object> inputs = inputs(target, targetExec.mode(), baselineId, batteryKw, prices, days,
                targetExec.params(), targetEst, baselineParams, baselineEst);
        String fingerprint = sha256(toJson(inputs));
        if (fingerprint.equals(fingerprintOf(strategyService.latestEvaluation(target.getId())))) {
            metrics.strategyEvalSkipped("unchanged");
            log.debug("策略评估跳过（输入与最近一次评估相同）, siteId={}, targetId={}", siteId, target.getId());
            return false;
        }
        StrategyEvaluation record = strategyService.evaluate(target.getId(), window.start(), window.end(), days,
                baselineEst.windowArbitrage(), targetEst.windowArbitrage(),
                toJson(detail(fingerprint, inputs, targetEst, baselineEst)));
        if (record == null) {
            // V88：双实例并发评估同一输入，唯一索引使本实例未落库（另一实例已评估）。
            metrics.strategyEvalSkipped("dedup-by-unique-index");
            log.debug("策略评估被唯一索引去重（另一实例已评估相同输入）, siteId={}, targetId={}",
                    siteId, target.getId());
            return false;
        }
        metrics.strategyEvaluated();
        log.info("策略离线评估落库: siteId={}, targetId={}, baseline={}, window=[{},{}], "
                        + "baseline={}元, target={}元, improvement={}%",
                siteId, target.getId(), baselineId, window.start(), window.end(),
                baselineEst.windowArbitrage(), targetEst.windowArbitrage(), record.getImprovementPct());
        return true;
    }

    /** 站点最新 canary（同站多 canary 只评估版本号最大者） */
    private DispatchStrategy latestCanary(Long siteId) {
        return strategyMapper.selectList(new LambdaQueryWrapper<DispatchStrategy>()
                        .eq(DispatchStrategy::getSiteId, siteId)
                        .eq(DispatchStrategy::getStatus, "canary"))
                .stream().max(Comparator.comparingInt(
                        s -> s.getVersionNo() == null ? 0 : s.getVersionNo())).orElse(null);
    }

    /**
     * 估算输入：决定结果的全部因素（指纹即对它取摘要；评估窗口日期不影响结果，不纳入）。
     * 同时记原始配置参数与估算实际采用的参数：截断/去重后结果相同的配置改动（如比例 150→100）
     * 也会让指纹变化而重评，宁可多评一次不漏判。原始参数按键排序，避免 Map 迭代序随 JVM 启动变化。
     */
    private Map<String, Object> inputs(DispatchStrategy target, String targetMode, Object baselineId,
                                       BigDecimal batteryKw, List<BigDecimal> prices, int days,
                                       Map<String, Object> targetConfigured,
                                       StrategyArbitrageEstimator.Estimate targetEst,
                                       Map<String, Object> baselineConfigured,
                                       StrategyArbitrageEstimator.Estimate baselineEst) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("model", MODEL);
        inputs.put("targetStrategyId", target.getId());
        inputs.put("targetVersionNo", target.getVersionNo());
        inputs.put("targetMode", targetMode);
        inputs.put("targetConfiguredParams", new TreeMap<>(targetConfigured));
        inputs.put("targetParams", actionParams(targetEst));
        inputs.put("baselineStrategyId", baselineId);
        inputs.put("baselineConfiguredParams", new TreeMap<>(baselineConfigured));
        inputs.put("baselineParams", actionParams(baselineEst));
        inputs.put("storageKw", plain(batteryKw));
        inputs.put("storageHours", estimator.storageHours());
        inputs.put("roundTripEfficiency", estimator.roundTripEfficiency());
        inputs.put("hourlyPrices", prices.stream().map(p -> p == null ? null : plain(p)).toList());
        inputs.put("sampleDays", days);
        return inputs;
    }

    /** 估算实际采用的动作参数（解析、去重、冲突与截断处理之后） */
    private static Map<String, Object> actionParams(StrategyArbitrageEstimator.Estimate est) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("chargeHours", est.chargeHours());
        params.put("dischargeHours", est.dischargeHours());
        params.put("chargePct", est.chargePct());
        params.put("dischargePct", est.dischargePct());
        return params;
    }

    /** detailJson：输入 + 指纹 + 两侧稳态日结果 + 口径假设（供审计/复算） */
    private Map<String, Object> detail(String fingerprint, Map<String, Object> inputs,
                                       StrategyArbitrageEstimator.Estimate targetEst,
                                       StrategyArbitrageEstimator.Estimate baselineEst) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("inputFingerprint", fingerprint);
        detail.put("inputs", inputs);
        detail.put("capacityKwh", targetEst.capacityKwh());
        detail.put("targetResult", result(targetEst));
        detail.put("baselineResult", result(baselineEst));
        detail.put("assumptions", List.of(
                "逐小时电价：第 h 小时按 h:00 命中的生效方案时段计价；方案未覆盖的小时不动作；"
                        + "每小时电量（充电折算到电网侧取电量、放电为放出量）按 HALF_UP 量化到 1e-6 kWh 后乘当时电价，"
                        + "收益与成本各自 HALF_UP 到分，日套利 = 收益 − 成本；复算须按同一算法重跑逐小时仿真，"
                        + "两位小数的电量合计与金额不能直接相乘互推",
                "可用容量 = 额定功率 × " + estimator.storageHours() + "h；往返效率 "
                        + estimator.roundTripEfficiency() + " 计入充电侧；充满即停、放空即停",
                "动作口径同执行引擎：在 chargeHours 即充（与放电冲突时充电优先），在 dischargeHours 即放；"
                        + "功率比例按 PCS 物理上限截断到 0–100（执行引擎下发值本身不截断）",
                "基线：目标为 canary 且现行 active 按时段执行时用 active，否则用内置基线（TOU 谷段充、峰段放、80%/70%）",
                "金额为策略按全站储能容量运行的潜力口径，未按 canaryPct 折算灰度覆盖比例（两侧同口径）"
                        + "——即全量潜力改善比例；灰度期实际观察到的改善约按 canaryPct 折算，不等于该比例",
                "稳态日：日初 SOC 取日末=日初的最小解，跨零点充放计入同一日；窗口套利 = 日套利 × 天数",
                "未计净负荷封顶（倒送）、自放电、SOC 保留与需量电费；用于策略相对排序与灰度推进，非财务结算口径"));
        return detail;
    }

    private static Map<String, Object> result(StrategyArbitrageEstimator.Estimate est) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dailyChargeKwh", est.dailyChargeKwh());
        result.put("dailyDischargeKwh", est.dailyDischargeKwh());
        result.put("dailyChargeCost", est.dailyChargeCost());
        result.put("dailyDischargeRevenue", est.dailyDischargeRevenue());
        result.put("dailyArbitrage", est.dailyArbitrage());
        result.put("windowArbitrage", est.windowArbitrage());
        result.put("conflictHours", est.conflictHours());
        result.put("unpricedHours", est.unpricedHours());
        return result;
    }

    /** 最近一次评估的输入指纹（旧口径记录无指纹 → null，必然重评） */
    private String fingerprintOf(StrategyEvaluation latest) {
        if (latest == null || latest.getDetailJson() == null) {
            return null;
        }
        try {
            JsonNode fp = objectMapper.readTree(latest.getDetailJson()).get("inputFingerprint");
            return fp == null ? null : fp.asText();
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            // 明细是审计依据：序列化失败宁可本站本次不落库（外层按站点记错误日志），也不落空明细
            throw new IllegalStateException("评估明细序列化失败", e);
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    /**
     * 评估窗口：闭区间 [start, end]，恰 {@link #days()} 个自然日。
     */
    record EvalWindow(LocalDate start, LocalDate end) {

        /** 截至昨日（含）的最近 N 个自然日（N &lt; 1 按 1） */
        static EvalWindow endingYesterday(LocalDate today, int windowDays) {
            LocalDate end = today.minusDays(1);
            return new EvalWindow(end.minusDays(Math.max(1, windowDays) - 1L), end);
        }

        int days() {
            return (int) (end.toEpochDay() - start.toEpochDay()) + 1;
        }
    }
}
