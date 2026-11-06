package com.energy.vpp.service;

import com.energy.common.exception.BusinessException;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppDispatchMapper;
import com.energy.vpp.mapper.VppSettlementMapper;
import com.energy.vpp.mapper.VppSigningMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VppSettlementService} 单元测试。
 *
 * <p>mock 签约 adjustableKw=500，2 条调度 (100kW×2h, 80kW×3h)：
 * total = 500×15 + (100×2 + 80×3)×0.5 = 7500 + 220 = 7720。</p>
 */
@ExtendWith(MockitoExtension.class)
class VppSettlementServiceTest {

    @Mock
    private VppSigningMapper vppSigningMapper;

    @Mock
    private VppDispatchMapper vppDispatchMapper;

    @Mock
    private VppSettlementMapper vppSettlementMapper;

    /** 快照/指纹需要真实 Jackson，不用 mock */
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @InjectMocks
    private VppSettlementService vppSettlementService;

    @Test
    @DisplayName("容量补偿7500 + 电量补偿220 → total=7720")
    void should_total7720_when_adjustable500AndTwoDispatches() {
        VppSigning signing = new VppSigning();
        signing.setId(1L);
        signing.setAdjustableKw(new BigDecimal("500"));
        signing.setStatus("signed");
        when(vppSigningMapper.selectForUpdate(1L)).thenReturn(signing);

        VppDispatch d1 = new VppDispatch();
        d1.setId(11L);
        d1.setDispatchDate(LocalDate.of(2026, 10, 10));
        d1.setReductionKw(new BigDecimal("100"));
        d1.setHours(new BigDecimal("2"));
        VppDispatch d2 = new VppDispatch();
        d2.setId(12L);
        d2.setDispatchDate(LocalDate.of(2026, 10, 20));
        d2.setReductionKw(new BigDecimal("80"));
        d2.setHours(new BigDecimal("3"));
        when(vppDispatchMapper.selectList(any())).thenReturn(List.of(d1, d2));

        VppSettlement s = vppSettlementService.settle(1L, "2026-10");

        assertEquals(0, new BigDecimal("7500.00").compareTo(s.getCapacityCompensation()));
        assertEquals(0, new BigDecimal("220.00").compareTo(s.getEnergyCompensation()));
        assertEquals(0, new BigDecimal("7720.00").compareTo(s.getTotal()));

        ArgumentCaptor<VppSettlement> captor = ArgumentCaptor.forClass(VppSettlement.class);
        verify(vppSettlementMapper).insert(captor.capture());
        VppSettlement written = captor.getValue();
        assertEquals(0, new BigDecimal("7720.00").compareTo(written.getTotal()));
        // 首结即版本 1 / current，并落输入快照与创建时间
        assertEquals(1, written.getBillVersion());
        assertEquals(VppSettlementService.LIFECYCLE_CURRENT, written.getLifecycle());
        assertNotNull(written.getCreatedAt());
        assertNull(written.getReversedOf());
        assertNotNull(written.getInputSnapshot());
        assertTrue(written.getInputSnapshot().contains("\"capacityKw\":\"500\""));
        assertTrue(written.getInputSnapshot().contains("\"priceSource\":\"fallback\""));
        assertTrue(written.getInputSnapshot().contains("\"dispatchInputs\""));
    }

    @Test
    @DisplayName("签约行级单价：容量 20 / 电量 0.8 → 500×20 + 220×0.8 = 10160")
    void should_useSigningRowPrices_when_configured() {
        VppSigning signing = new VppSigning();
        signing.setId(4L);
        signing.setAdjustableKw(new BigDecimal("500"));
        signing.setCapacityPricePerKw(new BigDecimal("20"));
        signing.setEnergyPricePerKwh(new BigDecimal("0.8"));
        signing.setStatus("signed");
        when(vppSigningMapper.selectForUpdate(4L)).thenReturn(signing);

        VppDispatch d = new VppDispatch();
        d.setDispatchDate(LocalDate.of(2026, 10, 10));
        d.setReductionKw(new BigDecimal("100"));
        d.setHours(new BigDecimal("2"));
        when(vppDispatchMapper.selectList(any())).thenReturn(List.of(d));

        VppSettlement s = vppSettlementService.settle(4L, "2026-10");

        assertEquals(0, new BigDecimal("10000.00").compareTo(s.getCapacityCompensation()));
        assertEquals(0, new BigDecimal("160.00").compareTo(s.getEnergyCompensation()));
        assertEquals(0, new BigDecimal("10160.00").compareTo(s.getTotal()));
        // 所用单价与来源回显（对账用，入库）
        assertEquals(0, new BigDecimal("20").compareTo(s.getCapacityPriceUsed()));
        assertEquals(0, new BigDecimal("0.8").compareTo(s.getEnergyPriceUsed()));
        assertEquals("signing", s.getPriceSource());
    }

    @Test
    @DisplayName("历史签约无单价：回退旧固定价 15/0.5 并标注 fallback 来源")
    void should_fallbackToLegacyPrices_when_signingPricesNull() {
        VppSigning signing = new VppSigning();
        signing.setId(5L);
        signing.setAdjustableKw(new BigDecimal("500"));
        signing.setStatus("signed");
        when(vppSigningMapper.selectForUpdate(5L)).thenReturn(signing);
        when(vppDispatchMapper.selectList(any())).thenReturn(List.of());

        VppSettlement s = vppSettlementService.settle(5L, "2026-10");

        assertEquals(0, new BigDecimal("7500.00").compareTo(s.getCapacityCompensation()));
        assertEquals(0, BigDecimal.ZERO.compareTo(s.getEnergyCompensation()));
        assertEquals(0, new BigDecimal("15").compareTo(s.getCapacityPriceUsed()));
        assertEquals(0, new BigDecimal("0.5").compareTo(s.getEnergyPriceUsed()));
        assertEquals("fallback", s.getPriceSource());
    }

    @Test
    @DisplayName("未知终止日 / 非法期间格式拒绝结算")
    void should_reject_when_terminatedWithoutDateOrBadPeriod() {
        VppSigning terminated = new VppSigning();
        terminated.setId(2L);
        terminated.setStatus("terminated");
        when(vppSigningMapper.selectForUpdate(2L)).thenReturn(terminated);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> vppSettlementService.settle(2L, "2026-10")).getCode(),
                "历史 terminated 缺生效日不得猜测有效月");

        VppSigning signed = new VppSigning();
        signed.setId(3L);
        signed.setStatus("signed");
        when(vppSigningMapper.selectForUpdate(3L)).thenReturn(signed);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> vppSettlementService.settle(3L, "2026/10")).getCode());
    }

    @Test
    @DisplayName("已解约但有生效日：终止前合法月份仍可结算")
    void should_allowHistoricallyValidMonth_when_terminatedWithDate() {
        VppSigning signing = new VppSigning();
        signing.setId(6L);
        signing.setStatus("terminated");
        signing.setStartDate(LocalDate.of(2026, 1, 1));
        signing.setEndDate(LocalDate.of(2026, 12, 31));
        signing.setTerminationEffectiveDate(LocalDate.of(2026, 10, 1));
        signing.setAdjustableKw(new BigDecimal("500"));
        when(vppSigningMapper.selectForUpdate(6L)).thenReturn(signing);
        when(vppDispatchMapper.selectList(any())).thenReturn(List.of());

        VppSettlement s = vppSettlementService.settle(6L, "2026-09");
        assertEquals(0, new BigDecimal("7500.00").compareTo(s.getTotal()));
        assertTrue(s.getInputSnapshot().contains("\"validThrough\":\"2026-09-30\""),
                "快照有效区间应止于解约生效日前一天");
    }

    @Test
    @DisplayName("解约生效后月份不可结算（按 min(endDate, 终止日-1) 判断）")
    void should_rejectMonthAfterTermination() {
        VppSigning signing = new VppSigning();
        signing.setId(7L);
        signing.setStatus("terminated");
        signing.setStartDate(LocalDate.of(2026, 1, 1));
        signing.setEndDate(LocalDate.of(2026, 12, 31));
        signing.setTerminationEffectiveDate(LocalDate.of(2026, 10, 1));
        signing.setAdjustableKw(new BigDecimal("500"));
        when(vppSigningMapper.selectForUpdate(7L)).thenReturn(signing);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> vppSettlementService.settle(7L, "2026-10"));
        assertTrue(ex.getMessage().contains("不在签约有效区间内"), ex.getMessage());
    }

    @Test
    @DisplayName("只结算已结束月份：当月/未来月 409")
    void should_rejectUnfinishedMonth() {
        VppSigning signing = new VppSigning();
        signing.setId(8L);
        signing.setStatus("signed");
        signing.setAdjustableKw(new BigDecimal("500"));
        when(vppSigningMapper.selectForUpdate(8L)).thenReturn(signing);

        assertEquals(409, assertThrows(BusinessException.class,
                () -> vppSettlementService.settle(8L, YearMonth.now().toString())).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> vppSettlementService.settle(8L, YearMonth.now().plusMonths(1).toString())).getCode());
    }
}
