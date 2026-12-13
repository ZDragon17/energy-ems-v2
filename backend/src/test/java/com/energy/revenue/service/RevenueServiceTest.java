package com.energy.revenue.service;

import com.energy.revenue.dto.InvestmentResponse;
import com.energy.revenue.entity.RevenueDaily;
import com.energy.revenue.mapper.RevenueDailyMapper;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link RevenueService} 单元测试：投资额真实化（site.initial_investment）与月折算口径。
 */
@ExtendWith(MockitoExtension.class)
class RevenueServiceTest {

    @Mock
    private RevenueDailyMapper revenueDailyMapper;

    @Mock
    private SiteMapper siteMapper;

    @Mock
    private TelemetryRevenueInputAssembler telemetryAssembler;

    /** 复审 PF-05：investment/monthRevenueSummary 改 SQL 聚合——mock 聚合行 */
    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @InjectMocks
    private RevenueService revenueService;

    private RevenueDaily daily(long id, String total, String serviceFee) {
        RevenueDaily d = new RevenueDaily();
        d.setId(id);
        d.setSiteId(1L);
        d.setRevenueDate(LocalDate.now());
        d.setTotal(new BigDecimal(total));
        d.setServiceFee(new BigDecimal(serviceFee));
        return d;
    }

    @Test
    @DisplayName("站点未配置初始投资额：investment 返回 null + 提示语，不返回假数")
    void should_returnNullInvestmentWithMessage_when_siteNotConfigured() {
        Site site = new Site();
        site.setId(1L);
        when(siteMapper.selectById(1L)).thenReturn(site);
        when(revenueDailyMapper.selectMaps(any())).thenReturn(List.of(
                java.util.Map.of("total_sum", "160.00", "day_count", 2)));

        InvestmentResponse resp = revenueService.investment(1L);

        assertNull(resp.getInitialInvestment());
        assertEquals("站点未配置初始投资额", resp.getMessage());
        assertNull(resp.getPaybackMonths());
        // 月均 = (100+60)/2 × 当月天数（×lengthOfMonth 替代 ×30）
        BigDecimal expected = new BigDecimal("80")
                .multiply(BigDecimal.valueOf(YearMonth.now().lengthOfMonth()))
                .setScale(2, java.math.RoundingMode.HALF_UP);
        assertEquals(0, expected.compareTo(resp.getMonthlyAverage()));
    }

    @Test
    @DisplayName("已配置投资额：paybackMonths 按真实投资额与月均收益计算")
    void should_calculatePayback_when_investmentConfigured() {
        Site site = new Site();
        site.setId(1L);
        site.setInitialInvestment(new BigDecimal("1200000"));
        when(siteMapper.selectById(1L)).thenReturn(site);
        when(revenueDailyMapper.selectMaps(any())).thenReturn(List.of(
                java.util.Map.of("total_sum", "1000.00", "day_count", 1)));

        InvestmentResponse resp = revenueService.investment(1L);

        assertEquals(0, new BigDecimal("1200000").compareTo(resp.getInitialInvestment()));
        assertNull(resp.getMessage());
        int daysInMonth = YearMonth.now().lengthOfMonth();
        // 月均 = 1000 × daysInMonth；回本 = 1200000 / (1000×daysInMonth) 向上取整
        int expectedMonths = (int) Math.ceil(1200000.0 / (1000.0 * daysInMonth));
        assertEquals(expectedMonths, resp.getPaybackMonths());
    }

    @Test
    @DisplayName("monthRevenueSummary：当月套利/需量节省/服务费三项求和（2 位小数）")
    void should_sumThreeRevenueItems_when_monthRevenueSummary() {
        RevenueDaily a = daily(1, "100.00", "10.005");
        a.setArbitrageFee(new BigDecimal("12.345"));
        a.setDemandSaveFee(new BigDecimal("1.00"));
        RevenueDaily b = daily(2, "60.00", "8.00");
        b.setArbitrageFee(new BigDecimal("0.005"));
        b.setDemandSaveFee(new BigDecimal("2.50"));
        when(revenueDailyMapper.selectMaps(any())).thenReturn(List.of(java.util.Map.of(
                "arbitrage_sum", "12.350",
                "demand_sum", "3.50",
                "service_sum", "18.005")));

        RevenueService.MonthRevenueSummary summary = revenueService.monthRevenueSummary(1L, YearMonth.now());

        assertEquals(0, new BigDecimal("12.35").compareTo(summary.arbitrageFee()));
        assertEquals(0, new BigDecimal("3.50").compareTo(summary.demandSaveFee()));
        assertEquals(0, new BigDecimal("18.01").compareTo(summary.serviceFee()));
    }
}
