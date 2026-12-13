package com.energy.system.config;

import com.energy.common.config.SaTokenConfigure;
import com.energy.system.service.TenantAccessService;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 注册租户可用状态门（顺序 20：登录校验 0 → 上下文恢复 10 → 租户状态 20 → 模块门 30）。
 *
 * <p>注册放在 system（租户主表归属方），common 不反向依赖 system；
 * 匿名白名单复用 {@link SaTokenConfigure#ANON}，避免两份清单漂移。
 * 额外放行 {@code /api/auth/logout}：停用租户的用户仍可主动退出。</p>
 */
@Configuration
public class TenantAccessWebConfig implements WebMvcConfigurer {

    private final TenantAccessService tenantAccessService;

    public TenantAccessWebConfig(TenantAccessService tenantAccessService) {
        this.tenantAccessService = tenantAccessService;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AccountAccessInterceptor(tenantAccessService))
                .addPathPatterns("/api/**")
                .excludePathPatterns(SaTokenConfigure.ANON)
                .excludePathPatterns("/api/auth/logout")
                .order(20);
    }
}
