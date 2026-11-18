package com.energy.system.service;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.system.dto.LoginReq;
import com.energy.system.entity.SysUser;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.service.impl.AuthServiceImpl;
import com.energy.common.spi.TenantModuleProvider;
import com.energy.common.spi.VisibleSitesProvider;
import com.energy.common.security.SessionRevocationService;
import com.energy.system.service.TenantAccessService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * 登录线程 ThreadLocal 卫生（R179）：/api/auth/login 在拦截器 ANON 白名单内，
 * TenantContextInterceptor 曾对其整体跳过；login 写入的租户上下文若随 Tomcat 线程
 * 回池残留，会被匿名端点（/api/white-label/public 读 TenantContext.tenantId）读到，
 * 返回他人租户的白标品牌。
 *
 * <p>断言：login 成功返回与抛错两条路径，结束后 TenantContext 均为空。</p>
 */
class LoginThreadLocalHygieneTest {

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        org.slf4j.MDC.clear();
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void loginFailureLeavesNoResidue() {
        AuthServiceImpl svc = service(user("wronguser", 2L));
        LoginReq req = new LoginReq();
        req.setUsername("wronguser");
        req.setPassword("wrong-pass");
        assertThrows(BusinessException.class, () -> svc.login(req));
        assertEmpty("登录失败路径不得残留租户上下文");
    }

    @Test
    void loginSuccessClearsContextBeforeReturning() {
        AuthServiceImpl svc = service(user("tenant2_user", 2L));
        LoginReq req = new LoginReq();
        req.setUsername("tenant2_user");
        req.setPassword("right-pass");
        var request = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/auth/login");
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        org.slf4j.MDC.put("traceId", "login-trace");
        // Successful login records diagnostic identity without granting thread-local authority.
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class);
             var logs = new com.energy.common.logging.CapturedLogs(AuthServiceImpl.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn("TOKEN_SECRET");
            stp.when(StpUtil::getSession).thenReturn(mock(SaSession.class));
            var response = svc.login(req);
            org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("site:read"), response.getPermissions());
            org.junit.jupiter.api.Assertions.assertEquals("TOKEN_SECRET", response.getToken());
            org.junit.jupiter.api.Assertions.assertEquals(77L, response.getUser().getId());
            org.junit.jupiter.api.Assertions.assertEquals(List.of("TENANT_ADMIN", "SITE_OPERATOR"), response.getRoles());
            org.junit.jupiter.api.Assertions.assertEquals(List.of("billing"), response.getModules());
            org.junit.jupiter.api.Assertions.assertEquals(2L, request.getAttribute(com.energy.common.config.TenantContextInterceptor.MDC_TENANT_ATTR));
            org.junit.jupiter.api.Assertions.assertEquals(77L, request.getAttribute(com.energy.common.config.TenantContextInterceptor.MDC_USER_ATTR));
            var event = logs.single("event=auth.login.succeeded");
            org.junit.jupiter.api.Assertions.assertEquals(ch.qos.logback.classic.Level.INFO, event.getLevel());
            org.junit.jupiter.api.Assertions.assertEquals("login-trace", event.getMDCPropertyMap().get("traceId"));
            org.junit.jupiter.api.Assertions.assertEquals("2", event.getMDCPropertyMap().get("tenantId"));
            org.junit.jupiter.api.Assertions.assertEquals("77", event.getMDCPropertyMap().get("userId"));
            for (String secret : java.util.List.of("right-pass", "TOKEN_SECRET", "tenant2_user"))
                assertFalse(event.getFormattedMessage().contains(secret));
            stp.verify(() -> StpUtil.login(77L), org.mockito.Mockito.times(1));
        }
        assertEmpty("登录成功返回后不得残留租户上下文");
    }

    private void assertEmpty(String msg) {
        assertNull(TenantContext.getTenantId(), msg + "（tenantId）");
        assertNull(TenantContext.getUserId(), msg + "（userId）");
        assertNull(TenantContext.getVisibleSiteIds(), msg + "（visibleSiteIds）");
        assertFalse(TenantContext.isCrossTenant(), msg + "（crossTenant）");
    }

    /** 密码统一 "right-pass"；用户属于给定租户 */
    private SysUser user(String username, Long tenantId) {
        SysUser u = new SysUser();
        u.setId(77L);
        u.setUsername(username);
        u.setPassword(encoder.encode("right-pass"));
        u.setStatus(1);
        u.setTenantId(tenantId);
        u.setPasswordChanged(Boolean.TRUE);
        return u;
    }

    private AuthServiceImpl service(SysUser user) {
        SysUserMapper userMapper = mock(SysUserMapper.class);
        when(userMapper.selectOne(any())).thenReturn(user);
        when(userMapper.selectById(any(Long.class))).thenReturn(user);

        ISysUserService userService = mock(ISysUserService.class);
        when(userService.getPerms(any())).thenReturn(java.util.Set.of("site:read"));

        VisibleSitesProvider sites = mock(VisibleSitesProvider.class);
        when(sites.visibleSiteIds(any())).thenReturn(java.util.List.of());

        TenantModuleProvider modules = mock(TenantModuleProvider.class);
        when(modules.enabledModules(any())).thenReturn(java.util.Set.of("billing"));

        SysRoleMapper roleMapper = mock(SysRoleMapper.class);
        when(roleMapper.selectRoleCodesByUserId(any())).thenReturn(List.of("TENANT_ADMIN", "SITE_OPERATOR"));

        LoginRateLimiter limiter = mock(LoginRateLimiter.class);
        TenantAccessService access = mock(TenantAccessService.class);
        SessionRevocationService revocation = mock(SessionRevocationService.class);

        return new AuthServiceImpl(userMapper, userService, sites, modules, roleMapper,
                encoder, limiter, access, revocation);
    }
}
