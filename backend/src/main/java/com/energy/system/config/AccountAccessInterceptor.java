package com.energy.system.config;

import com.energy.common.context.TenantContext;
import com.energy.system.service.TenantAccessService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 租户可用状态拦截器：登录态请求在恢复租户上下文之后、模块门之前校验租户未停用。
 *
 * <p>注册顺序 20：{@code SaInterceptor}（0，登录校验）→ {@code TenantContextInterceptor}
 * （10，恢复上下文）→ 本拦截器（20）→ {@code TenantModuleInterceptor}（30）。
 * 停用租户的旧 token 在下一次请求即被拒绝（当前实例缓存短 TTL 内生效），
 * 不依赖 token 是否已被注销（多实例/漂移会话同样收敛）。</p>
 *
 * <p>{@code /api/auth/logout} 显式放行：停用后用户必须还能主动退出；
 * 设备 API-Key 匿名入口不在本拦截器注册范围（与用户登录门分离）。</p>
 */
public class AccountAccessInterceptor implements HandlerInterceptor {

    private final TenantAccessService tenantAccessService;

    public AccountAccessInterceptor(TenantAccessService tenantAccessService) {
        this.tenantAccessService = tenantAccessService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        tenantAccessService.requireActive(TenantContext.getTenantId());
        return true;
    }
}
