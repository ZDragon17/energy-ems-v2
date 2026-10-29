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
    private final TelemetryRevenueInputAssembler telemetryAssembler;

    /** 初始投资示例（元），后续接资产台账 */
    private static final BigDecimal MOCK_INITIAL_INVESTMENT = new BigDecimal("1200000");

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
                .multiply(BigDecimal.valueOf(30))
                .setScale(2, RoundingMode.HALF_UP);

        InvestmentResponse resp = new InvestmentResponse();
        resp.setSiteId(siteId);
        resp.setMonthlyAverage(monthlyAverage);
        resp.setInitialInvestment(MOCK_INITIAL_INVESTMENT);
        try {
            resp.setPaybackMonths(investmentCalc.paybackMonths(
                    MOCK_INITIAL_INVESTMENT.doubleValue(), monthlyAverage.doubleValue()));
        } catch (BusinessException e) {
            resp.setPaybackMonths(null);
        }
        return resp;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
