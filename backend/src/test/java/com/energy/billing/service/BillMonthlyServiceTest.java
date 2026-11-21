package com.energy.billing.service;

import com.energy.billing.engine.BillingPeriodService;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillMonthlyMapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.engine.DemandCalculator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BillMonthlyService} 单元测试：F1 月单 = Σ日电度费 + 一次月需量×月价，
 * 未完月 422、已有月单 409（禁止静默替换）、缺日补跑账期锁检查。
 */
@ExtendWith(MockitoExtension.class)
class BillMonthlyServiceTest {

    private static final String PAST_MONTH = "2026-10";
    private static final LocalDate LOCKED_DAY = LocalDate.of(2026, 10, 15);

    @Mock
    private BillDailyMapper billDailyMapper;

    @Mock
    private BillMonthlyMapper billMonthlyMapper;

    @Mock
    private BillDailyService billDailyService;

    @Mock
    private BillingPeriodService periodService;

    @Mock
    private MonthlyDemandService monthlyDemandService;

    @Mock
    private DemandCalculator demandCalculator;

    /** 复审 G-2：账单行租户按站点归属盖章（billTenantOf）——单测按空站点列表回退会话租户口径 */
    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @InjectMocks
    private BillMonthlyService billMonthlyService;

    private BillDaily daily(LocalDate date, String kwh, String fee, String demandFee) {
        BillDaily d = new BillDaily();
        d.setSiteId(1L);
        d.setBillDate(date);
        d.setKwh(new BigDecimal(kwh));
        d.setEnergyFee(new BigDecimal(fee));
        d.setDemandFee(new BigDecimal(demandFee));
        d.setTotalFee(new BigDecimal(fee));
        return d;
    }

    private List<BillDaily> wholeMonth(String kwh, String fee, String demandFee) {
        List<BillDaily> list = new ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            list.add(daily(LocalDate.of(2026, 10, day), kwh, fee, demandFee));
        }
        return list;
    }

    @org.junit.jupiter.api.BeforeEach
    void stubSiteTenantLookup() {
        org.mockito.Mockito.lenient()
                .when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.eq(Long.class),
                        org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenReturn(java.util.List.of());
    }

    @Test
    @DisplayName("整月已过完且缺一天：先补跑缺失日账单再汇总（需量未配置 → 0）")
    void should_backfillMissingDaily_when_fullyPastMonth() {
        List<BillDaily> missing = new ArrayList<>();
        for (BillDaily d : wholeMonth("100", "10.00", "0")) {
            if (!d.getBillDate().equals(LOCKED_DAY)) {
                missing.add(d);
            }
        }
        when(billDailyMapper.selectList(any())).thenReturn(missing, wholeMonth("100", "10.00", "0"));
        when(monthlyDemandService.formalMonthlyDemand(any(), any())).thenReturn(null);

        billMonthlyService.generate(1L, PAST_MONTH);

        verify(billDailyService, times(1)).generate(1L, LOCKED_DAY);
        ArgumentCaptor<BillMonthly> captor = ArgumentCaptor.forClass(BillMonthly.class);
        verify(billMonthlyMapper).insert(captor.capture());
        assertEquals(0, new BigDecimal("310.00").compareTo(captor.getValue().getTotalFee()));
        assertEquals(0, BigDecimal.ZERO.setScale(2).compareTo(captor.getValue().getDemandFee()));
    }

    @Test
    @DisplayName("日账单齐全：不触发补跑")
    void should_notBackfill_when_dailiesComplete() {
        when(billDailyMapper.selectList(any())).thenReturn(wholeMonth("100", "10.00", "0"));
        when(monthlyDemandService.formalMonthlyDemand(any(), any())).thenReturn(null);

        billMonthlyService.generate(1L, PAST_MONTH);

        verify(billDailyService, never()).generate(any(), any());
    }

    @Test
    @DisplayName("零电量日（无遥测）仍计入汇总不拒绝，金额按 0")
    void should_includeZeroDays_when_noTelemetry() {
        when(billDailyMapper.selectList(any())).thenReturn(wholeMonth("0", "0.00", "0"));
        when(monthlyDemandService.formalMonthlyDemand(any(), any())).thenReturn(null);

        billMonthlyService.generate(1L, PAST_MONTH);

        verify(billDailyService, never()).generate(any(), any());
        ArgumentCaptor<BillMonthly> captor = ArgumentCaptor.forClass(BillMonthly.class);
        verify(billMonthlyMapper).insert(captor.capture());
        assertEquals(0, BigDecimal.ZERO.compareTo(captor.getValue().getTotalFee()));
    }

    @Test
    @DisplayName("尚未整月结束的月份：422 拒绝出正式月单")
    void should_reject422_when_monthNotElapsed() {
        String current = YearMonth.now().toString();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> billMonthlyService.generate(1L, current));

        assertEquals(422, ex.getCode());
        verify(billMonthlyMapper, never()).insert(any(BillMonthly.class));
        verify(billDailyService, never()).generate(any(), any());
    }

    @Test
    @DisplayName("已有正式月单：409 拒绝静默删除替换，原单不动、不补跑")
    void should_reject409_when_monthlyBillExists() {
        BillMonthly exist = new BillMonthly();
        exist.setId(999L);
        exist.setSiteId(1L);
        exist.setBillMonth(PAST_MONTH);
        exist.setTotalFee(new BigDecimal("123.45"));
        when(billMonthlyMapper.selectOne(any())).thenReturn(exist);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> billMonthlyService.generate(1L, PAST_MONTH));

        assertEquals(409, ex.getCode());
        verify(billMonthlyMapper, never()).insert(any(BillMonthly.class));
        verify(billMonthlyMapper, never()).deleteById(any(java.io.Serializable.class));
        verify(billDailyService, never()).generate(any(), any());
    }

    @Test
    @DisplayName("F1：月需量=一次合格需量×月价；不 SUM 日单旧需量费")
    void should_chargeMonthlyDemandOnce_withoutSummingDailyDemand() {
        // 日单 demandFee 故意留 99：旧口径 SUM 会得 3069；新口径只认一次 100kW×38
        when(billDailyMapper.selectList(any())).thenReturn(wholeMonth("100", "10.00", "99"));
        when(monthlyDemandService.formalMonthlyDemand(1L, YearMonth.of(2026, 10)))
                .thenReturn(new MonthlyDemandService.FormalDemand(new BigDecimal("100"), new BigDecimal("38")));
        when(demandCalculator.calculate(100.0, 38.0)).thenReturn(new BigDecimal("3800.00"));

        billMonthlyService.generate(1L, PAST_MONTH);

        ArgumentCaptor<BillMonthly> captor = ArgumentCaptor.forClass(BillMonthly.class);
        verify(billMonthlyMapper).insert(captor.capture());
        BillMonthly saved = captor.getValue();
        assertEquals(0, new BigDecimal("310.00").compareTo(saved.getEnergyFee()), "电度费=Σ日单电度费");
        assertEquals(0, new BigDecimal("3800.00").compareTo(saved.getDemandFee()), "需量费只计一次");
        assertEquals(0, new BigDecimal("4110.00").compareTo(saved.getTotalFee()));
    }

    @Test
    @DisplayName("缺日补跑遇锁定账期：409 拒绝，不写月单")
    void should_reject409_when_backfillDayLocked() {
        List<BillDaily> missing = new ArrayList<>();
        for (BillDaily d : wholeMonth("100", "10.00", "0")) {
            if (!d.getBillDate().equals(LOCKED_DAY)) {
                missing.add(d);
            }
        }
        when(billDailyMapper.selectList(any())).thenReturn(missing);
        when(periodService.isLocked(eq(1L), eq(LOCKED_DAY))).thenReturn(true);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> billMonthlyService.generate(1L, PAST_MONTH));

        assertEquals(409, ex.getCode());
        verify(billDailyService, never()).generate(any(), any());
        verify(billMonthlyMapper, never()).insert(any(BillMonthly.class));
    }
}
