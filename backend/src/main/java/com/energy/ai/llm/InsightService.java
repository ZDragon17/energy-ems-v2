package com.energy.ai.llm;

import com.energy.ai.model.AccuracyReport;
import com.energy.ai.model.ForecastPoint;
import com.energy.ai.model.ForecastResult;
import com.energy.ai.service.AiForecastService;
import com.energy.ai.service.DispatchOptimizer;
import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * AI 运营诊断：把站点近 7 天收益、在途告警、次日预测与调度建议汇总成事实表，交大模型写诊断。
 *
 * <p>可证伪：事实表 facts 原样随结果返回，模型结论可逐条对照；提示词要求只基于事实表、
 * 不编造数字。发送给模型的只有站点经营/设备统计数据，不含用户、口令、密钥、设备凭据。</p>
 *
 * <p>为什么缓存 10 分钟：诊断按日级数据生成，频繁刷新不会变，但每次都消耗模型额度。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InsightService {

    static final Duration CACHE_TTL = Duration.ofMinutes(10);
    private static final int REVENUE_DAYS = 7;

    static final String SYSTEM_PROMPT = """
            你是储能电站运营分析师。只依据用户给出的 JSON 事实表写诊断，不得编造事实表之外的数字。
            输出中文 Markdown，三节：
            ## 运行概况（2-3 句）
            ## 风险与异常（列点；无则写"无"）
            ## 建议（最多 3 条，每条说明依据的事实字段）
            某项数据为 null 或缺失时，明确说明"数据不足"，不要推测。""";

    private final LlmClient llmClient;
    private final AiForecastService forecastService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    private final Map<Long, Insight> cache = new ConcurrentHashMap<>();

    /**
     * 诊断结果。
     *
     * @param enabled     大模型是否启用（false 时 content 为提示语、facts 仍返回）
     * @param model       使用的模型/路由组
     * @param generatedAt 生成时间
     * @param content     诊断 Markdown
     * @param facts       发送给模型的事实表
     */
    public record Insight(boolean enabled, String model, Instant generatedAt, String content,
                          Map<String, Object> facts) {
    }

    public Insight insight(Long siteId, boolean refresh) {
        Insight cached = cache.get(siteId);
        if (!refresh && cached != null && cached.generatedAt().plus(CACHE_TTL).isAfter(Instant.now())) {
            return cached;
        }
        Map<String, Object> facts = collectFacts(siteId);
        if (!llmClient.enabled()) {
            return new Insight(false, null, Instant.now(),
                    "大模型未启用：请配置 energy.ai.llm.base-url（如本机 Magpie 网关）后重试。", facts);
        }
        String content = llmClient.chat(SYSTEM_PROMPT, "事实表：\n" + toJson(facts));
        Insight result = new Insight(true, llmClient.model(), Instant.now(), content, facts);
        cache.put(siteId, result);
        return result;
    }

    Map<String, Object> collectFacts(Long siteId) {
        LocalDate today = LocalDate.now();
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("today", today.toString());
        facts.put("revenueLast7Days", revenue(siteId, today));
        facts.put("activeAlerts", activeAlerts(siteId));
        facts.put("loadForecastTomorrow", optional(() -> summarize(forecastService.loadForecast(siteId, today.plusDays(1)))));
        facts.put("pvForecastTomorrow", optional(() -> summarize(forecastService.pvForecast(siteId, today.plusDays(1)))));
        facts.put("forecastAccuracyYesterday", optional(() -> accuracy(forecastService.accuracy(siteId, today.minusDays(1)))));
        facts.put("dispatchRecommendTomorrow", optional(() -> recommend(forecastService.recommend(siteId, today.plusDays(1)))));
        return facts;
    }

    /** 单项取数失败（站点未配置/无数据）记为原因而非整体失败，让模型如实说"数据不足" */
    private static Object optional(Supplier<Object> s) {
        try {
            return s.get();
        } catch (BusinessException e) {
            return Map.of("unavailable", e.getMessage());
        }
    }

    private List<Map<String, Object>> revenue(Long siteId, LocalDate today) {
        // 按日 SUM：冲正行与原行同日相抵，得到净值
        return jdbcTemplate.queryForList(
                "SELECT revenue_date AS date, SUM(arbitrage_fee) AS arbitrage, SUM(demand_save_fee) AS demand_save, "
                        + "SUM(charge_fee) AS charge, SUM(total) AS total FROM revenue_daily "
                        + "WHERE site_id = ? AND revenue_date >= ? AND revenue_date < ? "
                        + "GROUP BY revenue_date ORDER BY revenue_date",
                siteId, today.minusDays(REVENUE_DAYS), today);
    }

    private Map<String, Object> activeAlerts(Long siteId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("countByLevel", jdbcTemplate.queryForList(
                "SELECT level, COUNT(*) AS cnt FROM alert_record WHERE site_id = ? AND status = 'active' GROUP BY level",
                siteId));
        result.put("latest", jdbcTemplate.queryForList(
                "SELECT level, metric, value, message, occur_time FROM alert_record "
                        + "WHERE site_id = ? AND status = 'active' ORDER BY occur_time DESC LIMIT 5",
                siteId));
        return result;
    }

    private static Map<String, Object> summarize(ForecastResult r) {
        BigDecimal peak = BigDecimal.ZERO;
        int peakHour = 0;
        BigDecimal sum = BigDecimal.ZERO;
        for (ForecastPoint p : r.points()) {
            sum = sum.add(p.value());
            if (p.value().compareTo(peak) > 0) {
                peak = p.value();
                peakHour = p.hour();
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("basis", r.basis());
        m.put("sampleDays", r.sampleDays());
        m.put("peakKw", peak);
        m.put("peakHour", peakHour);
        m.put("dailyKwh", sum);
        return m;
    }

    private static Map<String, Object> accuracy(AccuracyReport a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", a.targetDate().toString());
        m.put("loadMapePct", a.loadMape());
        m.put("pvMapePct", a.pvMape());
        return m;
    }

    private static Map<String, Object> recommend(DispatchOptimizer.Recommendation r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("chargeHours", r.chargePlan().stream().map(ForecastPoint::hour).toList());
        m.put("dischargeHours", r.dischargePlan().stream().map(ForecastPoint::hour).toList());
        m.put("expectedArbitrageYuan", r.expectedArbitrage());
        return m;
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(o);
        } catch (Exception e) {
            throw new BusinessException(500, "事实表序列化失败: " + e.getMessage());
        }
    }
}
