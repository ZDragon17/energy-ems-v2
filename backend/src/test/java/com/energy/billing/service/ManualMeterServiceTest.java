package com.energy.billing.service;

import com.energy.billing.dto.ManualMeterRequest;
import com.energy.billing.entity.ManualMeter;
import com.energy.billing.mapper.ManualMeterMapper;
import com.energy.common.context.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * {@link ManualMeterService} 单元测试。
 *
 * <p>纯 Mockito，不连数据库；覆盖手工抄表录入的站点守卫（走查切片5 P1-6）：
 * 不可见站点拒绝写入，可见站点按当前租户落库。</p>
 */
@ExtendWith(MockitoExtension.class)
class ManualMeterServiceTest {

    @Mock
    private ManualMeterMapper manualMeterMapper;

    @InjectMocks
    private ManualMeterService manualMeterService;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("向不可见站点录入手工抄表 → SecurityException，不落库")
    void should_reject_when_siteNotVisible() {
        TenantContext.setTenantId(2L);
        TenantContext.setVisibleSiteIds(Set.of(100L));
        ManualMeterRequest req = new ManualMeterRequest();
        req.setSiteId(200L);
        req.setRecordDate(LocalDate.of(2026, 11, 6));
        req.setKwh(new BigDecimal("123.45"));

        assertThrows(SecurityException.class, () -> manualMeterService.create(req));
        verifyNoInteractions(manualMeterMapper);
    }

    @Test
    @DisplayName("向可见站点录入手工抄表 → 按当前租户落库")
    void should_insert_when_siteVisible() {
        TenantContext.setTenantId(2L);
        TenantContext.setVisibleSiteIds(Set.of(100L));
        ManualMeterRequest req = new ManualMeterRequest();
        req.setSiteId(100L);
        req.setRecordDate(LocalDate.of(2026, 11, 6));
        req.setKwh(new BigDecimal("123.45"));
        req.setRemark("手工抄表");

        ManualMeter saved = manualMeterService.create(req);

        assertEquals(2L, saved.getTenantId());
        assertEquals(100L, saved.getSiteId());
        assertEquals(new BigDecimal("123.45"), saved.getKwh());
        verify(manualMeterMapper).insert(saved);
    }
}
