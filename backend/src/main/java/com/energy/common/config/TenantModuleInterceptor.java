package com.energy.common.config;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.spi.TenantModuleProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Collections;
import java.util.Set;

/**
 * 租户模块裁剪的服务端校验：前端路由守卫只隐藏菜单，直接调接口仍可越权，必须在后端拦截。
 *
 * <p>注册在 TenantContextInterceptor 之后，此时 TenantContext 已恢复。
 * tenantId 缺失（旧会话）时对受控接口拒绝而非放行（fail-closed）。</p>
 */
public class TenantModuleInterceptor implements HandlerInterceptor {

    private final TenantModuleProvider provider;

    public TenantModuleInterceptor(TenantModuleProvider provider) {
        this.provider = provider;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // CORS 预检不带业务语义，交给 CORS 处理
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        Set<String> required = ModuleAccessRules.requiredModules(request.getMethod(), path);
        if (required == null) {
            return true;
        }
        Long tenantId = TenantContext.getTenantId();
        Set<String> enabled = tenantId == null ? Collections.emptySet() : provider.enabledModules(tenantId);
        for (String module : required) {
            if (enabled.contains(module)) {
                return true;
            }
        }
        throw new BusinessException(403, "当前租户未开通该功能模块");
    }
}
