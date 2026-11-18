package com.energy.common.config;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

/**
 * R179：匿名请求（无会话）经过拦截器时，线程上残留的租户上下文必须被清掉，
 * 否则 /api/white-label/public 等匿名端点会读到上一个请求遗留的 tenantId。
 */
class TenantContextInterceptorTest {

    private final TenantContextInterceptor interceptor = new TenantContextInterceptor();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void anonymousRequestWipesStaleContext() {
        TenantContext.setTenantId(5L);
        TenantContext.setUserId(9L);
        TenantContext.setVisibleSiteIds(Set.of(1L));
        TenantContext.setCrossTenant(true);

        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getSession)
                    .thenThrow(new NotLoginException("未提供 token", "login", NotLoginException.NOT_TOKEN));
            stp.when(StpUtil::getLoginIdAsLong)
                    .thenThrow(new NotLoginException("未提供 token", "login", NotLoginException.NOT_TOKEN));
            assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object()));
        }

        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getUserId());
        assertNull(TenantContext.getVisibleSiteIds());
        assertFalse(TenantContext.isCrossTenant());
    }

    @Test
    void asyncHandoffImmediatelyClearsAllAuthorizationThreadLocals() {
        TenantContext.setTenantId(5L);
        TenantContext.setUserId(9L);
        TenantContext.setVisibleSiteIds(Set.of(1L));
        TenantContext.setCrossTenant(true);
        interceptor.afterConcurrentHandlingStarted(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object());
        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getUserId());
        assertNull(TenantContext.getVisibleSiteIds());
        assertFalse(TenantContext.isCrossTenant());
    }

    @Test
    void afterCompletionRetainsDiagnosticIdentityBeforeClearingAuthorization() {
        TenantContext.setTenantId(5L);
        TenantContext.setUserId(9L);
        var request = new MockHttpServletRequest();
        interceptor.afterCompletion(request, new MockHttpServletResponse(), new Object(), null);
        org.junit.jupiter.api.Assertions.assertEquals(5L, request.getAttribute(TenantContextInterceptor.MDC_TENANT_ATTR));
        org.junit.jupiter.api.Assertions.assertEquals(9L, request.getAttribute(TenantContextInterceptor.MDC_USER_ATTR));
        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getUserId());
    }

    @Test
    void afterCompletionClearsContext() {
        TenantContext.setTenantId(5L);
        TenantContext.setCrossTenant(true);
        interceptor.afterCompletion(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object(), null);
        assertNull(TenantContext.getTenantId());
        assertFalse(TenantContext.isCrossTenant());
    }
}
