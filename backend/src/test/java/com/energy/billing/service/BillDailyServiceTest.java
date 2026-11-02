package com.energy.billing.service;

import com.energy.billing.entity.BillDaily;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillItemMapper;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BillDailyService} 单元测试。
 *
 * <p>mock ITariffComputeService 返回 TouComputeResult(peak=10, flat=20, valley=30, energyFee=55.5)，
 * mock {@link DemandCalculator} 返回 3040，断言 bill_daily.total_fee = 55.50 + 3040 = 3095.50。</p>
 */
@ExtendWith(MockitoExtension.class)
class BillDailyServiceTest {

    @Mock
    private BillDailyMapper billDailyMapper;

    @Mock
    private BillItemMapper billItemMapper;

    @Mock
    private ITariffComputeService tariffComputeService;

    @Mock
    private DemandCalculator demandCalculator;

    @Mock
    private TariffSnapshotService tariffSnapshotService;

    @InjectMocks
    private BillDailyService billDailyService;

    @Test
    @DisplayName("energyFee=55.50 + demandFee=3040 → totalFee=3095.50")
    void should_writeTotalFee3095_50_when_energyAndDemandGiven() {
        LocalDate date = LocalDate.of(2026, 10, 29);
        // 已存在账单查询：返回 null（首日生成）
        when(billDailyMapper.selectOne(any())).thenReturn(null);
        com.energy.billing.engine.TariffVersionSnapshot snap = new com.energy.billing.engine.TariffVersionSnapshot();
        snap.setId(77L);
        when(tariffSnapshotService.resolveSnapshot(any(), any())).thenReturn(snap);
        // 分时计算结果：peak=10 flat=20 valley=30 energyFee=55.5 maxDemandKw 任意
        when(tariffComputeService.compute(any(), any()))
                .thenReturn(new TouComputeResult(10.0, 20.0, 30.0, new BigDecimal("55.5"), 80.0, TouComputeResult.DEFAULT_DEMAND_PRICE));
        // 需量计算 mock 返回 3040（不关心入参）
        when(demandCalculator.calculate(anyDouble(), anyDouble()))
                .thenReturn(new BigDecimal("3040"));

        billDailyService.generate(1L, date);

        ArgumentCaptor<BillDaily> captor = ArgumentCaptor.forClass(BillDaily.class);
        verify(billDailyMapper).insert(captor.capture());
        BillDaily saved = captor.getValue();

        assertEquals(0, new BigDecimal("3095.50").compareTo(saved.getTotalFee()));
        assertEquals(0, new BigDecimal("55.50").compareTo(saved.getEnergyFee()));
        assertEquals(0, new BigDecimal("3040.00").compareTo(saved.getDemandFee()));
        assertEquals(0, new BigDecimal("60.00").compareTo(saved.getKwh()));
        assertEquals(77L, saved.getSnapshotId(), "账单应记录所用快照");
        assertEquals(BillDaily.STATUS_ACTIVE, saved.getStatus());
    }
}
