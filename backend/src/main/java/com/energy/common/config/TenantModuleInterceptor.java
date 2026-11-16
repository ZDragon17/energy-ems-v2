package com.energy.common.config;

import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.security.AccessCodes;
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
        // 双角色后台分离（admin 积木 = 平台管理面）：纯平台接口（anyOf 恰为 admin——
        // /api/system、/api/users、/api/licenses、/api/platform、站点/设备写、白标、电价、静默等）
        // 对客户租户用户一律 403，与菜单裁剪/modules 快照三层一致。
        // 含 admin 但有业务积木旁路的接口（如 /api/evcs/** = evcs|admin）不在此列——
        // 客户租户开通对应业务积木即可用（充电定价等后台页读端）。
        // 超管豁免（平台运维需要全量）。无会话（单测/系统调用）fail-closed 按客户侧拒。
        if (required.size() == 1 && required.contains(AccessCodes.MODULE_PLATFORM_ADMIN) && !TenantContextHolder.isSuperAdmin()) {
            throw new BusinessException(403, "平台管理功能仅平台方可用");
        }
        Long tenantId = TenantContext.getTenantId();
        Set<String> enabled = tenantId == null ? Collections.emptySet() : provider.enabledModules(tenantId);
        String expiredHit = null;
        Set<String> expired = tenantId == null ? Collections.emptySet() : provider.expiredModules(tenantId);
        for (String module : required) {
            if (enabled.contains(module)) {
                return true;
            }
            if (expired.contains(module) && expiredHit == null) {
                expiredHit = module;
            }
        }
        // 曾开通但已过期 → 提示续费；从未开通 → 提示开通（文案区分，前端据此引导）
        if (expiredHit != null) {
            throw new BusinessException(403, "功能模块授权已过期，请续费后使用（" + expiredHit + "）");
        }
        throw new BusinessException(403, "当前租户未开通该功能模块");
    }
}
