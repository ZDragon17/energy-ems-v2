package com.energy.common.filter;

import com.energy.common.config.TenantContextInterceptor;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/**
 * TraceId 过滤器：把本次请求的 traceId 回写响应头 {@code X-Trace-Id}，并在请求结束时
 * 记录结构化完成日志（event=http.request.completed），报障时用户给出的 ID 与日志一致。
 *
 * <p>traceId 权威来源是追踪上下文：Boot 的 ServerHttpObservationFilter
 * （HIGHEST_PRECEDENCE + 1）开启 HTTP span，MDC 的 traceId/spanId 由 tracing 写入与清理。
 * 本过滤器排在其后读取当前 span 的 traceId 回写响应头；tracing 未写 MDC（如单元测试的
 * mock tracer）时补写同值，保证完成日志行带 traceId，请求结束恢复原 MDC。</p>
 *
 * <p>无追踪上下文时（tracing 关闭/未接入）沿用原逻辑：优先透传上游 {@code X-Trace-Id}，
 * 否则生成完整 32 位 hex ID（8 位短 ID 碰撞概率不可忽略，full 32 与 W3C traceId 同宽）。</p>
 *
 * <p>完成日志降噪：只记 /api 前缀的请求；静态资源、/doc、/actuator/health 等非 API 噪音
 * 不记完成日志。高频遥测写入（/api/devices/telemetry）成功降为 DEBUG，4xx/5xx 永不降级。
 * 请求/响应内容不进日志：method、path（无 query）、状态、耗时之外零字段。</p>
 *
 * <p>异步（SSE 等）：控制器返回 emitter 后容器启动异步，初次分发返回时不伪称"完成"，
 * 记 event=http.request.async.started；ASYNC 二次分发只记本次分发结束，恢复同一 traceId，
 * 不把分发耗时当作整个连接生命周期。ERROR 容器错误页不重复记录初次抛出的异常。</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class TraceIdFilter extends OncePerRequestFilter {

    /** 回写/透传的请求头名 */
    static final String TRACE_HEADER = "X-Trace-Id";

    /** 本地生成的 traceId 长度：UUID 去横线后完整 32 位 hex（碰撞安全） */
    private static final int GENERATED_ID_LENGTH = 32;

    /** 透传 ID 最大长度：防止恶意超长请求头撑爆日志行 */
    private static final int MAX_HEADER_LENGTH = 64;

    /** 完成日志只覆盖 API 流量；其余（静态/doc/健康探针）为常规噪音不记 */
    private static final String API_PREFIX = "/api";

    /** 高频遥测写入端点：成功降 DEBUG（探活/批量上报量大），错误不降级 */
    private static final String TELEMETRY_PATH = "/api/devices/telemetry";

    private final ObjectProvider<Tracer> tracerProvider;

    public TraceIdFilter(ObjectProvider<Tracer> tracerProvider) {
        this.tracerProvider = tracerProvider;
    }

    /** 异步再分发也需要诊断作用域，防止异常处理器缺 traceId 或身份 MDC 残留。 */
    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    /**
     * 错误二次分发（ERROR dispatch，容器错误页）不进本过滤器：
     * 异常已在初次分发的 finally 里以 ERROR 全栈记录，重复进入会造成双份日志/伪完成。
     */
    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        long start = System.currentTimeMillis();
        boolean api = isApiPath(request);
        String method = request.getMethod();
        String path = request.getRequestURI().replaceAll("[\\r\\n\\t|]", "_");
        if (path.length() > 512) {
            path = path.substring(0, 512);
        }

        // traceId：当前 span 权威；无追踪上下文时透传上游头或生成完整 32 位 hex
        String traceId = resolveTraceId(request);
        request.setAttribute(TraceIdFilter.class.getName() + ".traceId", traceId);
        response.setHeader(TRACE_HEADER, traceId);

        Map<String, String> originalMdc = MDC.getCopyOfContextMap();
        Throwable chainFailure = null;
        boolean asyncStarted = false;
        try {
            // tracing 已写 MDC 时同值幂等；未写（tracing 关闭/mock）时补写，日志行可检索
            MDC.put("traceId", traceId);
            MDC.remove("tenantId");
            MDC.remove("userId");
            putIfPresent("tenantId", request, TenantContextInterceptor.MDC_TENANT_ATTR);
            putIfPresent("userId", request, TenantContextInterceptor.MDC_USER_ATTR);
            if (api) {
                MDC.put("httpMethod", method);
                MDC.put("path", path);
            }
            try {
                filterChain.doFilter(request, response);
                asyncStarted = request.isAsyncStarted();
            } catch (Throwable t) {
                // 过滤器链异常（MVC 处理之前/之外的抛出）：先记全栈再原样上抛，绝不吞没，
                // 也不在异常路径上补一条"完成"日志造成伪成功
                chainFailure = t;
                throw t;
            }
        } finally {
            try {
                if (api) {
                    // 租户/用户标识由 TenantContextInterceptor.afterCompletion 写入请求属性
                    // （会话恢复后、业务清理前快照）；此处就近放入本次作用域 MDC
                    putIfPresent("tenantId", request, TenantContextInterceptor.MDC_TENANT_ATTR);
                    putIfPresent("userId", request, TenantContextInterceptor.MDC_USER_ATTR);
                    if (chainFailure != null) {
                        log.error("event=http.request.chain.failed method={} path={} httpStatus={} error={}",
                                method, path, response.getStatus(), chainFailure.getClass().getName(), chainFailure);
                    } else if (asyncStarted) {
                        // SSE/异步：初次线程归还线程池，完成落在异步线程上，本过滤器不跟踪
                        log.info("event=http.request.async.started method={} path={} httpStatus={} "
                                        + "note=completion-not-tracked", method, path, response.getStatus());
                    } else if (request.getDispatcherType() == jakarta.servlet.DispatcherType.ASYNC) {
                        log.info("event=http.request.async.dispatched method={} path={} httpStatus={} dispatchMs={}",
                                method, path, response.getStatus(), System.currentTimeMillis() - start);
                    } else {
                        logCompleted(method, path, response.getStatus(), System.currentTimeMillis() - start);
                    }
                }
            } finally {
                // 线程复用场景下必须还原请求前 MDC，防串数据（含 tracing 写入的键也按原样恢复）
                if (originalMdc == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(originalMdc);
                }
            }
        }
    }

    /** 完成日志分级：5xx ERROR、4xx WARN（错误永不因高频端点降级）；遥测成功 DEBUG、其余成功 INFO */
    private void logCompleted(String method, String path, int status, long durationMs) {
        String event = "event=http.request.completed method={} path={} httpStatus={} durationMs={}";
        if (status >= 500) {
            log.error(event, method, path, status, durationMs);
        } else if (status >= 400) {
            log.warn(event, method, path, status, durationMs);
        } else if (TELEMETRY_PATH.equals(path)) {
            log.debug(event, method, path, status, durationMs);
        } else {
            log.info(event, method, path, status, durationMs);
        }
    }

    /** 请求属性存在时写入本次作用域 MDC（租户/用户快照） */
    private static void putIfPresent(String mdcKey, HttpServletRequest request, String attrName) {
        Object v = request.getAttribute(attrName);
        if (v != null) {
            MDC.put(mdcKey, String.valueOf(v));
        }
    }

    /** 是否 API 请求（完成日志覆盖范围） */
    private static boolean isApiPath(HttpServletRequest request) {
        return request.getRequestURI().startsWith(API_PREFIX);
    }

    /** 当前 span 的 traceId；无 tracer / 无当前 span 时为 null */
    private String currentSpanTraceId() {
        Tracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return null;
        }
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        String id = span.context().traceId();
        return id == null || id.isEmpty() ? null : id;
    }

    /**
     * 无追踪上下文时解析 traceId：优先复用上游透传的 X-Trace-Id，
     * 无头或头不合法时生成本地完整 32 位 hex ID。
     */
    private String resolveTraceId(HttpServletRequest request) {
        Object existing = request.getAttribute(TraceIdFilter.class.getName() + ".traceId");
        if (existing instanceof String id && isLegalTraceId(id)) {
            return id;
        }
        String spanTraceId = currentSpanTraceId();
        if (spanTraceId != null) {
            return spanTraceId;
        }
        String header = request.getHeader(TRACE_HEADER);
        if (isLegalTraceId(header)) {
            return header;
        }
        return UUID.randomUUID().toString().replace("-", "")
                .substring(0, GENERATED_ID_LENGTH);
    }

    /**
     * 头合法性校验：只接受字母、数字与 {@code . _ -}（防日志伪造/注入；
     * 日志 pattern 以 {@code |} 分隔字段，空格/竖线等会让日志解析错位）。
     */
    private boolean isLegalTraceId(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_HEADER_LENGTH) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
