package com.energy.system.service;

import com.energy.common.exception.BusinessException;
import com.energy.system.entity.SysTenant;
import com.energy.system.mapper.SysTenantMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 租户可用状态门：只有 status=1 且 deleted=0 放行；正负结果短 TTL 缓存、
 * 失效后立即重读、数据库故障不缓存为启用。
 */
class TenantAccessServiceTest {

    private SysTenant tenant(long id, int status, int deleted) {
        SysTenant t = new SysTenant();
        t.setId(id);
        t.setStatus(status);
        t.setDeleted(deleted);
        return t;
    }

    @Test
    void activePassesInactiveDeletedMissingAndNullRejected() {
        SysTenantMapper mapper = mock(SysTenantMapper.class);
        when(mapper.selectById(7L)).thenReturn(tenant(7L, 1, 0));
        when(mapper.selectById(8L)).thenReturn(tenant(8L, 0, 0));
        when(mapper.selectById(9L)).thenReturn(tenant(9L, 1, 1));
        when(mapper.selectById(10L)).thenReturn(null);
        TenantAccessService service = new TenantAccessService(mapper, 5);

        assertTrue(service.isActive(7L));
        assertDoesNotThrow(() -> service.requireActive(7L));
        assertFalse(service.isActive(8L), "status=0 停用");
        assertFalse(service.isActive(9L), "deleted=1 删除");
        assertFalse(service.isActive(10L), "不存在");
        assertFalse(service.isActive(null), "空租户不得当默认 1");

        BusinessException e = assertThrows(BusinessException.class, () -> service.requireActive(8L));
        assertEquals(403, e.getCode());
        assertEquals(403, assertThrows(BusinessException.class, () -> service.requireActive(null)).getCode());
    }

    @Test
    void positiveAndNegativeResultsCachedUntilInvalidated() {
        SysTenantMapper mapper = mock(SysTenantMapper.class);
        when(mapper.selectById(7L)).thenReturn(tenant(7L, 1, 0));
        TenantAccessService service = new TenantAccessService(mapper, 5);

        assertTrue(service.isActive(7L));
        assertTrue(service.isActive(7L));
        verify(mapper, times(1)).selectById(7L);

        // 停用后未失效前仍按 TTL 缓存（有界延迟），失效后立即读到新状态
        when(mapper.selectById(7L)).thenReturn(tenant(7L, 0, 0));
        assertTrue(service.isActive(7L), "TTL 内保持缓存值");
        service.invalidate(7L);
        assertFalse(service.isActive(7L), "失效后立即读停用状态");
        verify(mapper, times(2)).selectById(7L);
    }

    @Test
    void negativeResultIsCachedToo() {
        SysTenantMapper mapper = mock(SysTenantMapper.class);
        when(mapper.selectById(8L)).thenReturn(tenant(8L, 0, 0));
        TenantAccessService service = new TenantAccessService(mapper, 5);

        assertFalse(service.isActive(8L));
        assertFalse(service.isActive(8L));
        verify(mapper, times(1)).selectById(8L);
    }

    @Test
    void dbFailureIsNotCachedAsActive() {
        SysTenantMapper mapper = mock(SysTenantMapper.class);
        when(mapper.selectById(7L))
                .thenThrow(new RuntimeException("db down"))
                .thenReturn(tenant(7L, 0, 0));
        TenantAccessService service = new TenantAccessService(mapper, 5);

        assertThrows(RuntimeException.class, () -> service.isActive(7L));
        assertFalse(service.isActive(7L), "故障后不得把租户缓存为启用");
    }
}
