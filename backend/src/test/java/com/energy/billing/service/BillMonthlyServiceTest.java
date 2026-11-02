package com.energy.billing.service;

import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillMonthlyMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BillMonthlyService} 单元测试：月账单汇总前自动补跑缺失日账单（幂等）。
 */
@ExtendWith(MockitoExtension.class)
class BillMonthlyServiceTest {

    private static final String PAST_MONTH = "2026-10";

    @Mock
    private BillDailyMapper billDailyMapper;

    @Mock
    private BillMonthlyMapper billMonthlyMapper;

    @Mock
    private BillDailyService billDailyService;

    @InjectMocks
    private BillMonthlyService billMonthlyService;

    private BillDaily daily(LocalDate date, String kwh, String fee) {
        BillDaily d = new BillDaily();
        d.setSiteId(1L);
        d.setBillDate(date);
        d.setKwh(new BigDecimal(kwh));
        d.setEnergyFee(new BigDecimal(fee));
        d.setDemandFee(BigDecimal.ZERO);
        d.setTotalFee(new BigDecimal(fee));
        return d;
    }

    private List<BillDaily> wholeMonth(String kwh, String fee) {
        List<BillDaily> list = new ArrayList<>();
        for (int day = 1; day <= 31; day++) {
            list.add(daily(LocalDate.of(2026, 10, day), kwh, fee));
        }
        return list;
    }

    @Test
    @DisplayName("整月已过完且缺一天：先补跑缺失日账单再汇总")
    void should_backfillMissingDaily_when_fullyPastMonth() {
        // 当天 2026-11-02，2026-10 已整月过去；缺 10-15 一天
        List<BillDaily> missing = new ArrayList<>();
        for (BillDaily d : wholeMonth("100", "10.00")) {
            if (!d.getBillDate().equals(LocalDate.of(2026, 10, 15))) {
                missing.add(d);
            }
        }
        when(billDailyMapper.selectList(any())).thenReturn(missing, wholeMonth("100", "10.00"));

        billMonthlyService.generate(1L, PAST_MONTH);

        verify(billDailyService, times(1)).generate(1L, LocalDate.of(2026, 10, 15));
        ArgumentCaptor<BillMonthly> captor = ArgumentCaptor.forClass(BillMonthly.class);
        verify(billMonthlyMapper).insert(captor.capture());
        assertEquals(0, new BigDecimal("310.00").compareTo(captor.getValue().getTotalFee()));
    }

    @Test
    @DisplayName("日账单齐全：不触发补跑")
    void should_notBackfill_when_dailiesComplete() {
        when(billDailyMapper.selectList(any())).thenReturn(wholeMonth("100", "10.00"));

        billMonthlyService.generate(1L, PAST_MONTH);

        verify(billDailyService, never()).generate(any(), any());
    }

    @Test
    @DisplayName("零电量日（无遥测）仍计入汇总不拒绝，金额按 0")
    void should_includeZeroDays_when_noTelemetry() {
        when(billDailyMapper.selectList(any())).thenReturn(wholeMonth("0", "0.00"));

        billMonthlyService.generate(1L, PAST_MONTH);

        verify(billDailyService, never()).generate(any(), any());
        ArgumentCaptor<BillMonthly> captor = ArgumentCaptor.forClass(BillMonthly.class);
        verify(billMonthlyMapper).insert(captor.capture());
        assertEquals(0, BigDecimal.ZERO.compareTo(captor.getValue().getTotalFee()));
    }
}
