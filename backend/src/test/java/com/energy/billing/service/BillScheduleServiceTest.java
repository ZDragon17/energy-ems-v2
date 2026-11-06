package com.energy.billing.service;

import com.energy.billing.engine.BillingJobService;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link BillScheduleService} 单元测试。
 *
 * <p>只验证调度行为本身（遍历、隔离、开关），不真实触发 cron 时钟；
 * 调度统一走 {@link BillingJobService} 幂等引擎（version=1 例行生成），
 * 引擎语义由 BillingEngineIT/BillingScheduleIT 真库验证。</p>
 */
@ExtendWith(MockitoExtension.class)
class BillScheduleServiceTest {

    @Mock
    private SiteMapper siteMapper;

    @Mock
    private BillingJobService billingJobService;

    @Mock
    private BillDailyService billDailyService;

    @Mock
    private BillMonthlyService billMonthlyService;

    @InjectMocks
    private BillScheduleService billScheduleService;

    @BeforeEach
    void setUp() {
        // @InjectMocks 不处理 @Value，默认 boolean 为 false，这里手动开启
        ReflectionTestUtils.setField(billScheduleService, "scheduleEnabled", true);
    }

    private Site site(long id) {
        Site s = new Site();
        s.setId(id);
        s.setTenantId(1L);
        return s;
    }

    @Test
    @DisplayName("日账单：逐站点走幂等引擎且日期为昨日、version=1")
    void should_generateDailyBillForEachSite_withYesterdayDate() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));

        billScheduleService.generateDailyBills();

        LocalDate yesterday = LocalDate.now().minusDays(1);
        verify(billingJobService).runDailyBill(1L, yesterday, 1);
        verify(billingJobService).runDailyBill(2L, yesterday, 1);
    }

    @Test
    @DisplayName("日账单：单站点抛异常不阻断其余站点")
    void should_continueOtherSites_when_oneSiteFails() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        doThrow(new RuntimeException("模拟站点1计费失败"))
                .when(billingJobService).runDailyBill(eq(1L), any(), anyInt());

        billScheduleService.generateDailyBills();

        // 站点1失败后站点2仍被调用
        verify(billingJobService).runDailyBill(eq(2L), eq(LocalDate.now().minusDays(1)), eq(1));
    }

    @Test
    @DisplayName("日账单：开关关闭时不执行")
    void should_skipDailyBill_when_scheduleDisabled() {
        ReflectionTestUtils.setField(billScheduleService, "scheduleEnabled", false);

        billScheduleService.generateDailyBills();

        verifyNoInteractions(siteMapper, billingJobService);
    }

    @Test
    @DisplayName("月账单：逐站点走幂等引擎汇总上月（yyyy-MM）")
    void should_generateMonthlyBillForEachSite_withLastMonth() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));

        billScheduleService.generateMonthlyBills();

        String lastMonth = YearMonth.now().minusMonths(1).toString();
        verify(billingJobService).runMonthlyBill(1L, lastMonth, 1);
        verify(billingJobService).runMonthlyBill(2L, lastMonth, 1);
    }

    @Test
    @DisplayName("月账单：单站点抛异常不阻断其余站点")
    void should_continueOtherSites_when_monthlyOneSiteFails() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        doThrow(new RuntimeException("模拟站点1汇总失败"))
                .when(billingJobService).runMonthlyBill(eq(1L), any(), anyInt());

        billScheduleService.generateMonthlyBills();

        verify(billingJobService).runMonthlyBill(eq(2L), eq(YearMonth.now().minusMonths(1).toString()), eq(1));
    }

    @Test
    @DisplayName("月账单：开关关闭时不执行")
    void should_skipMonthlyBill_when_scheduleDisabled() {
        ReflectionTestUtils.setField(billScheduleService, "scheduleEnabled", false);

        billScheduleService.generateMonthlyBills();

        verifyNoInteractions(siteMapper, billingJobService);
    }

    @Test
    @DisplayName("无启用站点时直接跳过，不进入生成流程")
    void should_skip_when_noActiveSites() {
        when(siteMapper.selectList(any())).thenReturn(List.of());

        billScheduleService.generateDailyBills();

        verifyNoInteractions(billingJobService);
        verify(billingJobService, never()).runDailyBill(any(), any(), anyInt());
    }

    @Test
    @DisplayName("日收益：逐站点走幂等引擎且日期为昨日、version=1")
    void should_generateDailyRevenueForEachSite_withYesterdayDate() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));

        billScheduleService.generateDailyRevenues();

        LocalDate yesterday = LocalDate.now().minusDays(1);
        verify(billingJobService).runDailyRevenue(1L, yesterday, 1);
        verify(billingJobService).runDailyRevenue(2L, yesterday, 1);
    }

    @Test
    @DisplayName("日收益：单站点抛异常不阻断其余站点")
    void should_continueOtherSites_when_dailyRevenueOneSiteFails() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        doThrow(new RuntimeException("模拟站点1收益计算失败"))
                .when(billingJobService).runDailyRevenue(eq(1L), any(), anyInt());

        billScheduleService.generateDailyRevenues();

        verify(billingJobService).runDailyRevenue(eq(2L), eq(LocalDate.now().minusDays(1)), eq(1));
    }

    @Test
    @DisplayName("日收益：开关关闭时不执行")
    void should_skipDailyRevenue_when_scheduleDisabled() {
        ReflectionTestUtils.setField(billScheduleService, "scheduleEnabled", false);

        billScheduleService.generateDailyRevenues();

        verifyNoInteractions(siteMapper, billingJobService);
    }

    @Test
    @DisplayName("日账单：已有有效日账单的站点跳过，不自动修订历史")
    void should_skipDailyBill_when_activeBillExists() {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        when(billDailyService.hasActiveBill(1L, yesterday)).thenReturn(true);

        billScheduleService.generateDailyBills();

        verify(billingJobService, never()).runDailyBill(eq(1L), any(), anyInt());
        verify(billingJobService).runDailyBill(2L, yesterday, 1);
    }

    @Test
    @DisplayName("月账单：已有月账单的站点跳过，不自动重汇总替换")
    void should_skipMonthlyBill_when_monthlyBillExists() {
        String lastMonth = YearMonth.now().minusMonths(1).toString();
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        when(billMonthlyService.hasMonthlyBill(1L, lastMonth)).thenReturn(true);

        billScheduleService.generateMonthlyBills();

        verify(billingJobService, never()).runMonthlyBill(eq(1L), any(), anyInt());
        verify(billingJobService).runMonthlyBill(2L, lastMonth, 1);
    }
}
