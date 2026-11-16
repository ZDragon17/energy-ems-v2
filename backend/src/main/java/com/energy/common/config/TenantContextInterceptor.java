package com.energy.common.config;

import cn.dev33.satoken.exception.NotLoginException;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 每请求恢复 TenantContext 并在请求结束时清理。
 *
 * <p>为什么必须做：Tomcat 线程复用，ThreadLocal 不清理会串到下一个请求；
 * 不恢复则服务层拿到的是空上下文，站点隔离无从谈起。</p>
 */
public class TenantContextInterceptor implements HandlerInterceptor {

    /**
     * 已登录则从 Sa-Token 会话恢复租户上下文。
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // SSE 等异步请求的 afterCompletion 可能落在别的线程，原线程会残留上一请求的上下文；入口先清
        TenantContext.clear();
        try {
            TenantContextHolder.restoreFromSession();
        } catch (NotLoginException e) {
            // 未登录路径放行给 SaInterceptor 统一拒绝
        }
        return true;
    }

    /**
     * 请求结束清理 ThreadLocal，防止线程复用串数据。
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        TenantContext.clear();
    }
}
