package com.energy.demand;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * 需量分析服务（纯展示，读账单不参与计费）。
 *
 * <p>数据源与口径（复审 B-2 修正：日单需量费按 F1 业务确认恒 0，原 javadoc
 * 「DemandCalculator 按需量单价实算」已过时）：</p>
 * <ul>
 *   <li>{@code demandFee}：bill_daily.demand_fee——F1 口径（2026-11-06 业务确认）
 *       日单只收电度费，该列恒 0，仅作列位对齐保留；</li>
 *   <li>{@code maxDemandKw}：bill_item（bill_type=daily, item_type=demand）明细里的
 *       当日最大需量观测值——计费引擎生成日单时写入，是日粒度唯一的真实需量数据；</li>
 *   <li>{@code formalDemandFee}：bill_monthly.demand_fee 窗口内月份合计——正式月需量费
 *       由月账单按「进线 15 分钟平均需量月最大值 × 需量价」单独结算，仅当站点在
 *       {@code energy.billing.demand.meters-by-site} 显式配置进线表后才非 0。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DemandService {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbcTemplate;

    /** 日粒度费用/需量序列（窗口 [start, end)，仅 active 账单）。 */
    public List<Map<String, Object>> series(Long siteId, LocalDate start, LocalDate end) {
        TenantContext.assertSiteVisible(siteId);
        return loadRows(siteId, start, end);
    }

    /** 月度汇总（前端月份视图用）：需量电费 / 电费 / 合计 / 正式月需量费。 */
    public Map<String, Object> monthlySummary(Long siteId, LocalDate start, LocalDate end) {
        TenantContext.assertSiteVisible(siteId);
        Map<String, Object> out = summarize(loadRows(siteId, start, end));
        out.put("formalDemandFee", formalDemandFee(siteId, start, end));
        return out;
    }

    /**
     * 窗口内月份的正式月需量费合计（bill_monthly.demand_fee）。
     *
     * <p>bill_monthly 一站一月一行，按月字符串（yyyy-MM）落在窗口首尾月之间过滤；
     * 含 generated/confirmed/paid 全部状态（分析页看的是账面金额，不区分收款进度）。</p>
     */
    private BigDecimal formalDemandFee(Long siteId, LocalDate start, LocalDate end) {
        if (end.isBefore(start) || end.equals(start)) {
            return BigDecimal.ZERO.setScale(2, java.math.RoundingMode.HALF_UP);
        }
        String ymStart = YearMonth.from(start).toString();
        String ymEnd = YearMonth.from(end.minusDays(1)).toString();
        BigDecimal sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(demand_fee), 0) FROM bill_monthly "
                        + "WHERE site_id = ? AND bill_month >= ? AND bill_month <= ?",
                BigDecimal.class, siteId, ymStart, ymEnd);
        return (sum == null ? BigDecimal.ZERO : sum).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** 月度汇总（内部：series 已守卫后复用，避免二次校验与查询——复审 P3）。 */
    private Map<String, Object> summarize(List<Map<String, Object>> rows) {
        BigDecimal demand = BigDecimal.ZERO;
        BigDecimal energy = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        int days = 0;
        for (Map<String, Object> r : rows) {
            demand = demand.add(nvl(r.get("demandFee")));
            energy = energy.add(nvl(r.get("energyFee")));
            total = total.add(nvl(r.get("totalFee")));
            days++;
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("demandFee", demand.setScale(2, java.math.RoundingMode.HALF_UP));
        out.put("energyFee", energy.setScale(2, java.math.RoundingMode.HALF_UP));
        out.put("totalFee", total.setScale(2, java.math.RoundingMode.HALF_UP));
        out.put("billDays", days);
        return out;
    }

    private List<Map<String, Object>> loadRows(Long siteId, LocalDate start, LocalDate end) {
        // 窗口上限（与 carbon/compute 同源口径，异构复审 P1-4）：bill_daily 一站一天一行，
        // 超长窗口虽不致巨列表，但 SQL 扫描与前端渲染无界，统一 366 天封顶
        if (start.plusDays(366).isBefore(end)) {
            throw new BusinessException(400, "需量窗口最长 366 天");
        }
        // LEFT JOIN bill_item 取当日最大需量观测值（日单生成时写入 demand 明细 detail_json）；
        // 老账单无明细行/无该字段时为 null，前端按缺省处理，不编造 0
        return jdbcTemplate.query(
                "SELECT d.bill_date, d.demand_fee, d.energy_fee, d.total_fee, d.kwh, i.detail_json "
                        + "FROM bill_daily d "
                        + "LEFT JOIN bill_item i ON i.bill_id = d.id "
                        + "AND i.bill_type = 'daily' AND i.item_type = 'demand' "
                        + "WHERE d.site_id = ? AND d.status = 'active' AND d.bill_date >= ? AND d.bill_date < ? "
                        + "ORDER BY d.bill_date",
                (rs, i) -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("date", rs.getDate("bill_date").toLocalDate().toString());
                    row.put("demandFee", rs.getBigDecimal("demand_fee"));
                    row.put("energyFee", rs.getBigDecimal("energy_fee"));
                    row.put("totalFee", rs.getBigDecimal("total_fee"));
                    row.put("kwh", rs.getBigDecimal("kwh"));
                    row.put("maxDemandKw", parseMaxDemandKw(rs.getString("detail_json")));
                    return row;
                },
                siteId, start, end);
    }

    /** 从需量明细 detail_json 解析当日最大需量（kW）；缺失/损坏返回 null（不编造 0）。 */
    private static Double parseMaxDemandKw(String detailJson) {
        if (detailJson == null || detailJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(detailJson);
            JsonNode kw = node.get("maxDemandKw");
            if (kw != null && kw.isNumber()) {
                return kw.asDouble();
            }
        } catch (Exception e) {
            log.warn("需量明细 detail_json 解析失败（按缺失处理）: {}", e.getMessage());
        }
        return null;
    }

    private static BigDecimal nvl(Object v) {
        return v == null ? BigDecimal.ZERO : (BigDecimal) v;
    }
}
