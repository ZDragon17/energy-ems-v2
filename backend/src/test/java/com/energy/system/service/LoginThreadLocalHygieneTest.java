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
        // login 内部会写满 TenantContext（tenantId=2/crossTenant=true 等），
        // 返回后必须由 finally 清空——拦截器对 /api/auth/login 不跑 afterCompletion。
        // StpUtil 静态调用（login/getTokenValue/getSession）mock 掉即可走通全流程。
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn("mock-token");
            stp.when(StpUtil::getSession).thenReturn(mock(SaSession.class));
            svc.login(req);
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
        when(userService.getPerms(any())).thenReturn(java.util.Set.of());

        VisibleSitesProvider sites = mock(VisibleSitesProvider.class);
        when(sites.visibleSiteIds(any())).thenReturn(java.util.List.of());

        TenantModuleProvider modules = mock(TenantModuleProvider.class);
        when(modules.enabledModules(any())).thenReturn(java.util.Set.of());

        SysRoleMapper roleMapper = mock(SysRoleMapper.class);
        when(roleMapper.selectRoleCodesByUserId(any())).thenReturn(List.of());

        LoginRateLimiter limiter = mock(LoginRateLimiter.class);
        TenantAccessService access = mock(TenantAccessService.class);
        SessionRevocationService revocation = mock(SessionRevocationService.class);

        return new AuthServiceImpl(userMapper, userService, sites, modules, roleMapper,
                encoder, limiter, access, revocation);
    }
}
