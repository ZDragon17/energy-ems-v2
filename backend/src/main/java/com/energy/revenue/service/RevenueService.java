package com.energy.revenue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.revenue.calc.InvestmentCalculator;
import com.energy.revenue.calc.TelemetryRevenueCalculator;
import com.energy.revenue.calc.TelemetryRevenueCalculator.RevenueBreakdown;
import com.energy.revenue.calc.TelemetryRevenueInput;
import com.energy.revenue.dto.InvestmentResponse;
import com.energy.revenue.entity.RevenueDaily;
import com.energy.revenue.mapper.RevenueDailyMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

/**
 * 收益服务。
 *
 * <p>纯计算委托给 {@code com.energy.revenue.calc} 下的无 Spring 依赖计算器，
 * 本类只负责数据聚合与持久化。</p>
 *
 * <p>输入真实化（口径待业务签字确认）：套利电量取自 PCS 遥测（chargeKwh /
 * dischargeKwh 逐时增量）、充电量取自充电桩遥测（chargingPower 小时功率求和）、
 * 价差读 tariff 生效方案；遥测缺失项回退 0（宁可少计不可多计）。</p>
 */
@Service
@RequiredArgsConstructor
public class RevenueService {

    private final RevenueDailyMapper revenueDailyMapper;
    private final com.energy.site.mapper.SiteMapper siteMapper;
    private final TelemetryRevenueInputAssembler telemetryAssembler;

    /** 数据感知重算守卫（复审 LC-02）用：当日遥测存在性探查 */
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private final InvestmentCalculator investmentCalc = new InvestmentCalculator();
    private final TelemetryRevenueCalculator telemetryCalc = new TelemetryRevenueCalculator();

    /**
     * 计算并写入某站点某日的收益。
     *
     * @param siteId 站点ID
     * @param date   日期
     * @return 写入后的收益记录
     */
    @Transactional
    public RevenueDaily calculateDaily(Long siteId, LocalDate date) {
        if (siteId == null || date == null) {
            throw new BusinessException("siteId 与 date 不能为空");
        }
        TenantContext.assertSiteVisible(siteId);

        // ---- 真实输入：device_telemetry / tariff 聚合（缺失项回退 0，见装配器 log.warn） ----
        TelemetryRevenueInput input = telemetryAssembler.assemble(siteId, date);
        RevenueBreakdown breakdown = telemetryCalc.calculate(input);

        BigDecimal arbitrage = breakdown.arbitrageFee();
        BigDecimal demandSave = breakdown.demandSaveFee();
        BigDecimal total = breakdown.total();

        RevenueDaily exist = revenueDailyMapper.selectOne(new LambdaQueryWrapper<RevenueDaily>()
                .eq(RevenueDaily::getSiteId, siteId)
                .eq(RevenueDaily::getRevenueDate, date));
        // 复审 LC-02：数据感知重算守卫——当日原始遥测缺失（可能已被 V71 保留策略清理）时，
        // 重算只能产出 0；若历史收益非零，delete-then-insert 会把正确历史清零，必须拒绝。
        // 有遥测（含走查夹具种下的旧账期数据）则放行正常重算；无历史/历史为零时写全零行无害。
        if (!hasTelemetry(siteId, date) && hasNonZeroRevenue(exist)) {
            throw new BusinessException(422, "账期 " + date + " 的原始遥测缺失（可能已过 V71 保留期），"
                    + "重算会把非零历史收益错误清零（原单 id=" + (exist == null ? "无" : exist.getId())
                    + "），已拒绝；如确需修正请先恢复当日原始遥测");
        }
        if (exist != null) {
            revenueDailyMapper.deleteById(exist.getId());
        }

        RevenueDaily d = new RevenueDaily();
        d.setTenantId(currentTenantId());
        d.setSiteId(siteId);
        d.setRevenueDate(date);
        d.setArbitrageFee(arbitrage);
        d.setDemandSaveFee(demandSave);
        d.setChargeFee(breakdown.chargeFee());
        d.setServiceFee(breakdown.serviceFee());
        d.setTotal(total);
        revenueDailyMapper.insert(d);
        return d;
    }

    /**
     * 分页查询日收益。
     *
     * @param siteId 站点ID
     * @param start  起始日期
     * @param end    结束日期
     * @param page   页码
     * @param size   每页大小
     * @return 分页
     */
    public Page<RevenueDaily> page(Long siteId, LocalDate start, LocalDate end, long page, long size) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<RevenueDaily> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            q.eq(RevenueDaily::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(RevenueDaily::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        if (start != null) {
            q.ge(RevenueDaily::getRevenueDate, start);
        }
        if (end != null) {
            q.le(RevenueDaily::getRevenueDate, end);
        }
        q.orderByDesc(RevenueDaily::getRevenueDate);
        return revenueDailyMapper.selectPage(new Page<>(page, size), q);
    }

    /**
     * 简单投资回收分析。
     *
     * @param siteId 站点ID
     * @return 投资回收分析
     */
    public InvestmentResponse investment(Long siteId) {
        if (siteId == null) {
            throw new BusinessException("siteId 不能为空");
        }
        TenantContext.assertSiteVisible(siteId);
        List<RevenueDaily> all = revenueDailyMapper.selectList(new LambdaQueryWrapper<RevenueDaily>()
                .eq(RevenueDaily::getSiteId, siteId));
        BigDecimal sum = BigDecimal.ZERO;
        int days = 0;
        for (RevenueDaily d : all) {
            sum = sum.add(nz(d.getTotal()));
            days++;
        }
        BigDecimal monthlyAverage = days == 0
                ? BigDecimal.ZERO
                : sum.divide(BigDecimal.valueOf(days), 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(java.time.YearMonth.now().lengthOfMonth()))
                .setScale(2, RoundingMode.HALF_UP);

        InvestmentResponse resp = new InvestmentResponse();
        resp.setSiteId(siteId);
        resp.setMonthlyAverage(monthlyAverage);
        // 投资额取站点台账（site.initial_investment，V14）；未配置返回 null + 提示语，不编造假数
        com.energy.site.entity.Site site = siteMapper.selectById(siteId);
        if (site == null) {
            throw new BusinessException(404, "站点不存在: " + siteId);
        }
        resp.setInitialInvestment(site.getInitialInvestment());
        if (site.getInitialInvestment() == null) {
            resp.setMessage("站点未配置初始投资额");
            resp.setPaybackMonths(null);
        } else {
            // 复审 P2-1：显式判空而非靠 NPE 控制流，避免吞掉 paybackMonths 内部真实 NPE
            try {
                resp.setPaybackMonths(investmentCalc.paybackMonths(
                        site.getInitialInvestment().doubleValue(), monthlyAverage.doubleValue()));
            } catch (BusinessException e) {
                resp.setPaybackMonths(null);
            }
        }
        return resp;
    }

    /**
     * 收益构成（内部只读）：某站点或全部可见站点同月 revenue_daily 的
     * 套利收益 / 需量管理节省 / 服务费收入合计。
     *
     * <p>供 /api/billing/composition 使用：费用与收益是两类账，不用购电成本
     * 推算收益。站点过滤口径与 {@link #page} 一致（siteId 空=按可见集合，
     * null=超管不过滤）；只读现存收益，不重算历史。</p>
     *
     * @param siteId 站点ID，可空
     * @param month  月份（选择规则由调用方保持：最新月账单所在月或当前月）
     * @return 三项合计（元，2 位小数）
     */
    public MonthRevenueSummary monthRevenueSummary(Long siteId, java.time.YearMonth month) {
        LambdaQueryWrapper<RevenueDaily> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            q.eq(RevenueDaily::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(RevenueDaily::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        q.ge(RevenueDaily::getRevenueDate, month.atDay(1));
        q.le(RevenueDaily::getRevenueDate, month.atEndOfMonth());
        BigDecimal arbitrage = BigDecimal.ZERO;
        BigDecimal demandSave = BigDecimal.ZERO;
        BigDecimal service = BigDecimal.ZERO;
        for (RevenueDaily d : revenueDailyMapper.selectList(q)) {
            arbitrage = arbitrage.add(nz(d.getArbitrageFee()));
            demandSave = demandSave.add(nz(d.getDemandSaveFee()));
            service = service.add(nz(d.getServiceFee()));
        }
        return new MonthRevenueSummary(
                arbitrage.setScale(2, RoundingMode.HALF_UP),
                demandSave.setScale(2, RoundingMode.HALF_UP),
                service.setScale(2, RoundingMode.HALF_UP));
    }

    /**
     * 同月收益三项合计（收益构成只读投影）。
     *
     * @param arbitrageFee  套利收益
     * @param demandSaveFee 需量管理节省
     * @param serviceFee    服务费收入
     */
    public record MonthRevenueSummary(BigDecimal arbitrageFee, BigDecimal demandSaveFee, BigDecimal serviceFee) {
    }

    /** 当日站点任一设备是否上报过遥测（数据感知守卫：有遥测即放行重算）。 */
    private boolean hasTelemetry(Long siteId, LocalDate date) {
        java.time.LocalDateTime dayStart = date.atStartOfDay();
        java.time.LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();
        Boolean hit = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM device_telemetry WHERE time >= ? AND time < ? "
                        + "AND device_sn IN (SELECT sn FROM device_instance WHERE site_id = ? AND deleted = 0))",
                Boolean.class, java.sql.Timestamp.valueOf(dayStart), java.sql.Timestamp.valueOf(dayEnd), siteId);
        return Boolean.TRUE.equals(hit);
    }

    /** 历史收益是否有非零分项（全零/缺历史时重算写全零行无害）。 */
    private static boolean hasNonZeroRevenue(RevenueDaily d) {
        return d != null && (nz(d.getTotal()).signum() != 0
                || nz(d.getArbitrageFee()).signum() != 0
                || nz(d.getDemandSaveFee()).signum() != 0
                || nz(d.getChargeFee()).signum() != 0
                || nz(d.getServiceFee()).signum() != 0);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
