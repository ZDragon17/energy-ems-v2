package com.energy.billing.service;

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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link BillScheduleService} 单元测试。
 *
 * <p>只验证调度行为本身（遍历、隔离、开关），不真实触发 cron 时钟；
 * 定时表达式由注解常量声明，真实触发由 G9 环境验证。</p>
 */
@ExtendWith(MockitoExtension.class)
class BillScheduleServiceTest {

    @Mock
    private SiteMapper siteMapper;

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
    @DisplayName("日账单：逐站点调用 generate 且日期为昨日")
    void should_generateDailyBillForEachSite_withYesterdayDate() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));

        billScheduleService.generateDailyBills();

        LocalDate yesterday = LocalDate.now().minusDays(1);
        verify(billDailyService).generate(1L, yesterday);
        verify(billDailyService).generate(2L, yesterday);
        verifyNoInteractions(billMonthlyService);
    }

    @Test
    @DisplayName("日账单：单站点抛异常不阻断其余站点")
    void should_continueOtherSites_when_oneSiteFails() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        doThrow(new RuntimeException("模拟站点1计费失败"))
                .when(billDailyService).generate(1L, LocalDate.now().minusDays(1));

        billScheduleService.generateDailyBills();

        // 站点1失败后站点2仍被调用
        verify(billDailyService).generate(2L, LocalDate.now().minusDays(1));
    }

    @Test
    @DisplayName("日账单：开关关闭时不执行")
    void should_skipDailyBill_when_scheduleDisabled() {
        ReflectionTestUtils.setField(billScheduleService, "scheduleEnabled", false);

        billScheduleService.generateDailyBills();

        verifyNoInteractions(siteMapper, billDailyService, billMonthlyService);
    }

    @Test
    @DisplayName("月账单：逐站点汇总上月（yyyy-MM）")
    void should_generateMonthlyBillForEachSite_withLastMonth() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));

        billScheduleService.generateMonthlyBills();

        String lastMonth = YearMonth.now().minusMonths(1).toString();
        verify(billMonthlyService).generate(1L, lastMonth);
        verify(billMonthlyService).generate(2L, lastMonth);
        verifyNoInteractions(billDailyService);
    }

    @Test
    @DisplayName("月账单：单站点抛异常不阻断其余站点")
    void should_continueOtherSites_when_monthlyOneSiteFails() {
        when(siteMapper.selectList(any())).thenReturn(List.of(site(1L), site(2L)));
        doThrow(new RuntimeException("模拟站点1汇总失败"))
                .when(billMonthlyService).generate(1L, YearMonth.now().minusMonths(1).toString());

        billScheduleService.generateMonthlyBills();

        verify(billMonthlyService).generate(2L, YearMonth.now().minusMonths(1).toString());
    }

    @Test
    @DisplayName("月账单：开关关闭时不执行")
    void should_skipMonthlyBill_when_scheduleDisabled() {
        ReflectionTestUtils.setField(billScheduleService, "scheduleEnabled", false);

        billScheduleService.generateMonthlyBills();

        verifyNoInteractions(siteMapper, billDailyService, billMonthlyService);
    }

    @Test
    @DisplayName("无启用站点时直接跳过，不进入生成流程")
    void should_skip_when_noActiveSites() {
        when(siteMapper.selectList(any())).thenReturn(List.of());

        billScheduleService.generateDailyBills();

        verifyNoInteractions(billDailyService);
        verify(billDailyService, never()).generate(any(), any());
    }
}
