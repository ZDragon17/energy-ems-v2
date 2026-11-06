package com.energy.demand;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 需量分析服务（纯展示，读账单不参与计费）。
 *
 * <p>数据源：bill_daily 日账单的 demand_fee / energy_fee / total_fee / kwh
 * （需量电费由计费引擎 DemandCalculator 按需量单价实算）。口径声明：账单未落
 * 「最大需量 kW」明细列，本页暂只呈现费用趋势；kW 级曲线待计费引擎补列后接入。</p>
 */
@Service
@RequiredArgsConstructor
public class DemandService {

    private final JdbcTemplate jdbcTemplate;

    /** 日粒度费用序列（窗口 [start, end)，仅 active 账单）。 */
    public List<Map<String, Object>> series(Long siteId, LocalDate start, LocalDate end) {
        TenantContext.assertSiteVisible(siteId);
        return loadRows(siteId, start, end);
    }

    /** 月度汇总（前端月份视图用）：需量电费 / 电费 / 合计。 */
    public Map<String, Object> monthlySummary(Long siteId, LocalDate start, LocalDate end) {
        TenantContext.assertSiteVisible(siteId);
        return summarize(loadRows(siteId, start, end));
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
        return jdbcTemplate.query(
                "SELECT bill_date, demand_fee, energy_fee, total_fee, kwh FROM bill_daily "
                        + "WHERE site_id = ? AND status = 'active' AND bill_date >= ? AND bill_date < ? "
                        + "ORDER BY bill_date",
                (rs, i) -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("date", rs.getDate("bill_date").toLocalDate().toString());
                    row.put("demandFee", rs.getBigDecimal("demand_fee"));
                    row.put("energyFee", rs.getBigDecimal("energy_fee"));
                    row.put("totalFee", rs.getBigDecimal("total_fee"));
                    row.put("kwh", rs.getBigDecimal("kwh"));
                    return row;
                },
                siteId, start, end);
    }

    private static BigDecimal nvl(Object v) {
        return v == null ? BigDecimal.ZERO : (BigDecimal) v;
    }
}
