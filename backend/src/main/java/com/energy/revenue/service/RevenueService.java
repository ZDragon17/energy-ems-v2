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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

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
        // 复审 X-01/W4-03：封账月收益不可重写——电费链在封账月有三道闸（日单 isLocked +
        // 月单存在 409 + 月单重算 409），收益链此前无同等闸，封账月的套利/需量节省/服务费
        // 会被手工重算静默改写且无版本留痕，月度勾稽（composition 卡片）事后漂移。
        // 按表直查 billing_period（同 alert 域模式）：revenue→billing 反向依赖会成模块环
        if (periodLocked(siteId, date)) {
            throw new BusinessException(409, "账期 " + date + " 所在账期已封账（locked），收益不可重写；"
                    + "如需修正请走财务更正流程");
        }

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
            // 硬 DELETE（无 @TableLogic）不会撞唯一索引；真正的并发败者冲突在下方 insert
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
        try {
            revenueDailyMapper.insert(d);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 复审 CC-04（R8 回归修正）：调度×手工并发重算双双穿过查重，先者 delete 成功
            // 后败者 insert 撞 UNIQUE(site_id,revenue_date)——数据收敛为 1 行，错误面 500→409
            throw new BusinessException(409, "该日收益正在被重算，请稍后刷新查看结果");
        }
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
        // 复审 PF-05：SQL 聚合替代全量拉行内存求和（历史行数随运营年限单调增长）
        Map<String, Object> row = revenueDailyMapper.selectMaps(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<RevenueDaily>()
                        .eq("site_id", siteId)
                        .select("COALESCE(SUM(total),0) AS total_sum, COUNT(*) AS day_count"))
                .stream().findFirst().orElse(Map.of());
        BigDecimal sum = row.get("total_sum") == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(row.get("total_sum")));
        int days = row.get("day_count") == null ? 0 : Integer.parseInt(String.valueOf(row.get("day_count")));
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
        // 复审 PF-05：SQL 聚合替代全量拉行（整月×全部可见站点，千站=3.1 万行/请求）
        com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<RevenueDaily> sq =
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>();
        if (siteId != null) {
            sq.eq("site_id", siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                sq.in("site_id", visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        sq.ge("revenue_date", month.atDay(1)).le("revenue_date", month.atEndOfMonth())
                .select("COALESCE(SUM(arbitrage_fee),0) AS arbitrage_sum, "
                        + "COALESCE(SUM(demand_save_fee),0) AS demand_sum, "
                        + "COALESCE(SUM(service_fee),0) AS service_sum");
        List<Map<String, Object>> rows = revenueDailyMapper.selectMaps(sq);
        Map<String, Object> r = rows.isEmpty() ? Map.of() : rows.get(0);
        return new MonthRevenueSummary(
                r.get("arbitrage_sum") == null ? BigDecimal.ZERO
                        : new BigDecimal(String.valueOf(r.get("arbitrage_sum"))).setScale(2, RoundingMode.HALF_UP),
                r.get("demand_sum") == null ? BigDecimal.ZERO
                        : new BigDecimal(String.valueOf(r.get("demand_sum"))).setScale(2, RoundingMode.HALF_UP),
                r.get("service_sum") == null ? BigDecimal.ZERO
                        : new BigDecimal(String.valueOf(r.get("service_sum"))).setScale(2, RoundingMode.HALF_UP));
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

    /**
     * 账期是否封账（复审 X-01）：与 {@code BillingPeriodService.isLocked} 同一查询语义
     * （site_id + status='locked' + [period_start, period_end] 覆盖 date），
     * 按表直查避免 revenue→billing 新增依赖方向（billing→revenue 已存在）。
     */
    private boolean periodLocked(Long siteId, LocalDate date) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM billing_period WHERE site_id = ? AND status = 'locked' "
                        + "AND period_start <= ? AND period_end >= ?",
                Integer.class, siteId, java.sql.Date.valueOf(date), java.sql.Date.valueOf(date));
        return cnt != null && cnt > 0;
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
