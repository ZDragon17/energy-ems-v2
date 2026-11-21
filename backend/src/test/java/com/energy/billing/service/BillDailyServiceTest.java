package com.energy.billing.service;

import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.engine.TariffVersionSnapshot;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillItem;
import com.energy.billing.mapper.BillDailyMapper;
import com.energy.billing.mapper.BillItemMapper;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BillDailyService} 单元测试：F1 日单只收电度费（demandFee=0）、
 * F3 先完成计算与校验再替换旧单（计算失败保留原单、并发条件更新）。记 60 kWh。
 */
@ExtendWith(MockitoExtension.class)
class BillDailyServiceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 10, 29);

    @Mock
    private BillDailyMapper billDailyMapper;

    @Mock
    private BillItemMapper billItemMapper;

    @Mock
    private ITariffComputeService tariffComputeService;

    @Mock
    private TariffSnapshotService tariffSnapshotService;

    /** 复审 G-2：账单行租户按站点归属盖章（billTenantOf）——单测按空站点列表回退会话租户口径 */
    @Mock
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @InjectMocks
    private BillDailyService billDailyService;

    /**
     * 纯单测无 Spring 容器：MyBatis-Plus 的 LambdaUpdateWrapper 需要实体列缓存，
     * 这里按 MapperBuilderAssistant 手工初始化（与真实容器同口径）。
     */
    @BeforeAll
    static void initMybatisPlusTableInfo() {
        org.apache.ibatis.builder.MapperBuilderAssistant assistant =
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new org.apache.ibatis.session.Configuration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, BillDaily.class);
    }

    // lenient 桩：站点查无行 → 回退会话租户（与单租户演示口径一致）
    @org.junit.jupiter.api.BeforeEach
    void stubSiteTenantLookup() {
        org.mockito.Mockito.lenient()
                .when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.eq(Long.class),
                        org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenReturn(java.util.List.of());
    }

    private void stubSnapshot() {
        TariffVersionSnapshot snap = new TariffVersionSnapshot();
        snap.setId(77L);
        when(tariffSnapshotService.resolveSnapshot(any(), any())).thenReturn(snap);
    }

    private void stubCompute() {
        when(tariffComputeService.compute(any(), any()))
                .thenReturn(new TouComputeResult(10.0, 20.0, 30.0, new BigDecimal("55.5"), 80.0,
                        TouComputeResult.DEFAULT_DEMAND_PRICE));
    }

    private static BillDaily existingActive() {
        BillDaily b = new BillDaily();
        b.setId(111L);
        b.setSiteId(1L);
        b.setBillDate(DATE);
        b.setKwh(new BigDecimal("1000.00"));
        b.setEnergyFee(new BigDecimal("800.00"));
        b.setDemandFee(BigDecimal.ZERO);
        b.setTotalFee(new BigDecimal("800.00"));
        b.setStatus(BillDaily.STATUS_ACTIVE);
        return b;
    }

    @Test
    @DisplayName("F1：日单 demandFee=0、totalFee=energyFee=55.50；需量明细仅观测并提示按月结算")
    void should_billEnergyOnly_when_dailyGenerated() {
        stubSnapshot();
        when(billDailyMapper.selectOne(any())).thenReturn(null);
        stubCompute();

        billDailyService.generate(1L, DATE);

        ArgumentCaptor<BillDaily> billCaptor = ArgumentCaptor.forClass(BillDaily.class);
        verify(billDailyMapper).insert(billCaptor.capture());
        BillDaily saved = billCaptor.getValue();
        assertEquals(0, new BigDecimal("55.50").compareTo(saved.getEnergyFee()));
        assertEquals(0, BigDecimal.ZERO.setScale(2).compareTo(saved.getDemandFee()), "日单不得收需量费");
        assertEquals(0, new BigDecimal("55.50").compareTo(saved.getTotalFee()), "总额=电度费");
        assertEquals(0, new BigDecimal("60.00").compareTo(saved.getKwh()));
        assertEquals(77L, saved.getSnapshotId());
        assertEquals(BillDaily.STATUS_ACTIVE, saved.getStatus());
        assertNull(saved.getReversedOf(), "首单无冲正来源");

        ArgumentCaptor<BillItem> itemCaptor = ArgumentCaptor.forClass(BillItem.class);
        verify(billItemMapper, times(2)).insert(itemCaptor.capture());
        List<BillItem> items = itemCaptor.getAllValues();
        BillItem demandItem = items.stream().filter(i -> "demand".equals(i.getItemType())).findFirst().orElseThrow();
        assertEquals(0, BigDecimal.ZERO.compareTo(demandItem.getAmount()), "需量明细金额必须为 0");
        assertTrue(demandItem.getDetailJson().contains("\"maxDemandKw\":80.0"), demandItem.getDetailJson());
        assertTrue(demandItem.getDetailJson().contains("observation-only"), demandItem.getDetailJson());
        assertTrue(demandItem.getDetailJson().contains("按月单独结算"), "应提示月需量单独结算");
    }

    @Test
    @DisplayName("F3：计算成功后才 supersede 旧单（compute 在 update 之前）")
    void should_computeBeforeSupersede_when_recalculating() {
        stubSnapshot();
        when(billDailyMapper.selectOne(any())).thenReturn(existingActive());
        when(billDailyMapper.update(any(), any())).thenReturn(1);
        stubCompute();

        billDailyService.generate(1L, DATE);

        InOrder order = inOrder(tariffComputeService, billDailyMapper);
        order.verify(billDailyMapper).selectOne(any());
        order.verify(tariffComputeService).compute(any(), any());
        order.verify(billDailyMapper).update(any(), any());

        ArgumentCaptor<BillDaily> captor = ArgumentCaptor.forClass(BillDaily.class);
        verify(billDailyMapper).insert(captor.capture());
        assertEquals(111L, captor.getValue().getReversedOf(), "新单应指向被替代旧单");
    }

    @Test
    @DisplayName("F3：compute 失败（422 计量不完整）→ 旧单保持 active，不写新单/明细")
    void should_keepOriginalBill_when_computeFails() {
        stubSnapshot();
        when(billDailyMapper.selectOne(any())).thenReturn(existingActive());
        when(tariffComputeService.compute(any(), any()))
                .thenThrow(new BusinessException(422, "当日计量不完整"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> billDailyService.generate(1L, DATE));

        assertEquals(422, ex.getCode());
        verify(billDailyMapper, never()).update(any(), any());
        verify(billDailyMapper, never()).insert(any(BillDaily.class));
        verify(billItemMapper, never()).insert(any(BillItem.class));
    }

    @Test
    @DisplayName("F3：并发条件更新落空（旧单已被他人替换）→ 409，不插入重复 active 单")
    void should_conflict_when_conditionalSupersedeLoses() {
        stubSnapshot();
        when(billDailyMapper.selectOne(any())).thenReturn(existingActive());
        when(billDailyMapper.update(any(), any())).thenReturn(0);
        stubCompute();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> billDailyService.generate(1L, DATE));

        assertEquals(409, ex.getCode());
        verify(billDailyMapper, never()).insert(any(BillDaily.class));
        verify(billItemMapper, never()).insert(any(BillItem.class));
    }
}
