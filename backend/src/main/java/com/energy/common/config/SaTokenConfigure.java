package com.energy.common.config;

import cn.dev33.satoken.dao.SaSessionForJacksonCustomized;
import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.strategy.SaStrategy;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.spi.TenantModuleProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Sa-Token 配置：除登录/文档/白标公开接口外，其余接口必须登录。
 */
@Configuration
public class SaTokenConfigure implements WebMvcConfigurer {

    /** 匿名放行路径（与 AccountAccessInterceptor 共享，不可再分别维护两份白名单） */
    public static final String[] ANON = {
            "/api/auth/login",
            "/api/white-label/public",
            // 设备侧认证入口（M2.4）：无登录态，仅凭 API-Key，匿名到达业务层校验
            "/api/device-auth/verify",
            // EMQX 认证/授权回调：broker 调用无登录态，判定逻辑凭设备 Key / 平台口令
            "/api/device-auth/emqx/authn",
            "/api/device-auth/emqx/authz",
            // 设备遥测 HTTP 直连（安全复审 P1-3）：设备凭 API-Key 认证，
            // 用户登录 token 不再是遥测写入口；匿名到达业务层，业务层强制验 Key
            "/api/devices/telemetry",
            "/doc.html",
            "/webjars/**",
            "/v3/api-docs/**",
            "/swagger-resources/**",
            "/favicon.ico"
    };

    private final TenantModuleProvider tenantModuleProvider;

    public SaTokenConfigure(TenantModuleProvider tenantModuleProvider) {
        this.tenantModuleProvider = tenantModuleProvider;
    }

    @Bean
    SmartInitializingSingleton compatibleRedisSessionFormat() {
        return () -> {
            SaStrategy.instance.sessionClassType = SaSessionForJacksonCustomized.class;
            SaStrategy.instance.setCreateSession(SaSessionForJacksonCustomized::new);
        };
    }

    /**
     * 注册拦截器：先登录校验（SaInterceptor），再恢复租户上下文（TenantContextInterceptor），
     * 最后校验租户模块开通（TenantModuleInterceptor）。
     *
     * <p>安全要点：Sa-Token 1.39 的 {@code new SaInterceptor()} 默认 isAnnotation=true，
     * 只拦截带 @SaCheck* 注解的方法——无注解端点全部匿名放行（实测 /api/devices
     * 匿名可读列表、/api/devices/telemetry 匿名可写遥测）。此处显式传 auth 函数
     * 强制对 /api/** 全量 checkLogin，白名单走 excludePathPatterns。</p>
     *
     * @param registry 拦截器注册器
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handler -> StpUtil.checkLogin()))
                .addPathPatterns("/api/**")
                .excludePathPatterns(ANON)
                .order(0);
        // 顺序在 SaInterceptor 之后：能进到这里的一定已登录，恢复上下文不会遇到未登录态。
        // 不排除 ANON（R179）：匿名 /api 路径同样要清 ThreadLocal——任何写过上下文的代码
        // （历史登录失败、内部任务）都会随 Tomcat 线程回池串进匿名业务端点
        // （/api/white-label/public 读 TenantContext.tenantId，会返回他人租户品牌）。
        registry.addInterceptor(new TenantContextInterceptor())
                .addPathPatterns("/api/**")
                .order(10);
        // 依赖上一个拦截器恢复的 TenantContext，顺序不可调换
        registry.addInterceptor(new TenantModuleInterceptor(tenantModuleProvider))
                .addPathPatterns("/api/**")
                .excludePathPatterns(ANON)
                .order(30);
    }

    /**
     * 供 AuthServiceImpl 登录成功后调用：写入会话（保持在本类聚合拦截器配置的语义）。
     */
    public static void storeSession(Long tenantId, java.util.Set<Long> visibleSiteIds) {
        TenantContextHolder.store(tenantId, visibleSiteIds);
    }
}

