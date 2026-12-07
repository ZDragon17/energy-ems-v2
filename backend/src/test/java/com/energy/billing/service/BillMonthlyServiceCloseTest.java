package com.energy.billing.service;

import com.energy.billing.engine.BillingPeriodService;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.mapper.BillMonthlyMapper;
import com.energy.common.context.TenantContext;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BillMonthlyServiceCloseTest {

    @Test
    void rejectsInvisibleBillBeforeRequestingSiteLock() {
        BillMonthlyMapper bills = mock(BillMonthlyMapper.class);
        BillingPeriodService periods = mock(BillingPeriodService.class);
        BillMonthlyService service = new BillMonthlyService(null, bills, null, periods, null, null, null);
        BillMonthly bill = new BillMonthly();
        bill.setTenantId(1L);
        bill.setSiteId(20L);
        when(bills.selectById(42L)).thenReturn(bill);
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(Set.of(10L));
        try {
            assertThrows(SecurityException.class, () -> service.close(42L));
            verifyNoInteractions(periods);
        } finally {
            TenantContext.clear();
        }
    }
}
