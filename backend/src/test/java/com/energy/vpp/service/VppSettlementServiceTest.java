package com.energy.vpp.service;

import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppDispatchMapper;
import com.energy.vpp.mapper.VppSettlementMapper;
import com.energy.vpp.mapper.VppSigningMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @InjectMocks
    private VppSettlementService vppSettlementService;

    @Test
    @DisplayName("容量补偿7500 + 电量补偿220 → total=7720")
    void should_total7720_when_adjustable500AndTwoDispatches() {
        VppSigning signing = new VppSigning();
        signing.setId(1L);
        signing.setAdjustableKw(new BigDecimal("500"));
        signing.setStatus("signed");
        when(vppSigningMapper.selectById(1L)).thenReturn(signing);

        VppDispatch d1 = new VppDispatch();
        d1.setDispatchDate(LocalDate.of(2026, 10, 10));
        d1.setReductionKw(new BigDecimal("100"));
        d1.setHours(new BigDecimal("2"));
        VppDispatch d2 = new VppDispatch();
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
        assertEquals(0, new BigDecimal("7720.00").compareTo(captor.getValue().getTotal()));
    }

    @Test
    @DisplayName("已解约签约拒绝结算 / 非法期间格式拒绝结算")
    void should_reject_when_terminatedOrBadPeriod() {
        VppSigning terminated = new VppSigning();
        terminated.setId(2L);
        terminated.setStatus("terminated");
        when(vppSigningMapper.selectById(2L)).thenReturn(terminated);
        org.junit.jupiter.api.Assertions.assertThrows(
                com.energy.common.exception.BusinessException.class,
                () -> vppSettlementService.settle(2L, "2026-10"));

        VppSigning signed = new VppSigning();
        signed.setId(3L);
        signed.setStatus("signed");
        when(vppSigningMapper.selectById(3L)).thenReturn(signed);
        org.junit.jupiter.api.Assertions.assertThrows(
                com.energy.common.exception.BusinessException.class,
                () -> vppSettlementService.settle(3L, "2026/10"));
    }
}
