package com.energy.common.config;

import cn.dev33.satoken.exception.NotLoginException;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.slf4j.MDC;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 每请求恢复 TenantContext 并在请求结束时清理。
 *
 * <p>为什么必须做：Tomcat 线程复用，ThreadLocal 不清理会串到下一个请求；
 * 不恢复则服务层拿到的是空上下文，站点隔离无从谈起。</p>
 *
 * <p>日志上下文：会话恢复后写入诊断 MDC 和请求属性；TraceIdFilter 在 REQUEST/ASYNC
 * 分发作用域结束时还原 MDC，完成摘要可在权限上下文清理后读取身份快照。</p>
 *
 * <p>异步交接（SSE）：控制器返回 emitter 后请求线程立即归还线程池，afterCompletion
 * 要等异步结束才在别的线程跑——afterConcurrentHandlingStarted 在交接线程上即刻清理，
 * 不跨线程恢复安全上下文（异步线程不为此恢复 TenantContext）。</p>
 */
public class TenantContextInterceptor implements AsyncHandlerInterceptor {

    /** 请求属性：日志用租户快照（TraceIdFilter 完成日志读取） */
    public static final String MDC_TENANT_ATTR = "com.energy.logging.tenantId";

    /** 请求属性：日志用用户快照（TraceIdFilter 完成日志读取） */
    public static final String MDC_USER_ATTR = "com.energy.logging.userId";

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
        recordLogIdentity(TenantContext.getTenantId(), TenantContext.getUserId());
        return true;
    }

    /** 诊断身份不参与授权；请求属性供过滤器在权限上下文清理后记录摘要。 */
    public static void recordLogIdentity(Long tenantId, Long userId) {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return;
        }
        if (tenantId != null) {
            attrs.getRequest().setAttribute(MDC_TENANT_ATTR, tenantId);
            MDC.put("tenantId", tenantId.toString());
        }
        if (userId != null) {
            attrs.getRequest().setAttribute(MDC_USER_ATTR, userId);
            MDC.put("userId", userId.toString());
        }
    }

    /**
     * 异步开始（SSE/DeferredResult 等）：请求线程即刻归还容器线程池，
     * 上下文不能等异步结束才清（那已经在别的线程）。
     */
    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request,
                                               HttpServletResponse response, Object handler) {
        TenantContext.clear();
    }

    /**
     * 请求结束：先把租户/用户快照进请求属性供完成日志关联，再清理 ThreadLocal，
     * 防止线程复用串数据。
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        if (TenantContext.getTenantId() != null) {
            request.setAttribute(MDC_TENANT_ATTR, TenantContext.getTenantId());
        }
        if (TenantContext.getUserId() != null) {
            request.setAttribute(MDC_USER_ATTR, TenantContext.getUserId());
        }
        TenantContext.clear();
    }
}
