package com.energy.common.filter;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * TraceId 过滤器：把本次请求的 traceId 回写响应头 {@code X-Trace-Id}，让前端/调用方报障时
 * 给出的 ID 与日志一致。
 *
 * <p>接入 OTel 后 traceId 的唯一来源是追踪上下文：Boot 的 ServerHttpObservationFilter
 * （HIGHEST_PRECEDENCE + 1）开启 HTTP span，MDC 的 traceId/spanId 由 tracing 写入与清理，
 * 跨服务串链路走 W3C {@code traceparent} 请求头。本过滤器排在其后，只读取当前 span 的
 * traceId 回写响应头，不碰 MDC。</p>
 *
 * <p>无追踪上下文时（tracing 关闭/未接入）沿用原逻辑：优先透传上游 {@code X-Trace-Id}，
 * 否则生成 8 位短 ID，写入 MDC 并在请求结束时清理（防容器线程复用串号）。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class TraceIdFilter extends OncePerRequestFilter {

    /** 回写/透传的请求头名 */
    static final String TRACE_HEADER = "X-Trace-Id";

    /** 短 ID 长度：UUID 去横线后截取前 8 位 */
    private static final int SHORT_ID_LENGTH = 8;

    /** 透传 ID 最大长度：防止恶意超长请求头撑爆日志行 */
    private static final int MAX_HEADER_LENGTH = 64;

    private final ObjectProvider<Tracer> tracerProvider;

    public TraceIdFilter(ObjectProvider<Tracer> tracerProvider) {
        this.tracerProvider = tracerProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String spanTraceId = currentSpanTraceId();
        if (spanTraceId != null) {
            response.setHeader(TRACE_HEADER, spanTraceId);
            filterChain.doFilter(request, response);
            return;
        }
        String traceId = resolveTraceId(request);
        response.setHeader(TRACE_HEADER, traceId);
        try {
            MDC.put("traceId", traceId);
            // 异常继续上抛交给全局处理器，本过滤器不做任何吞没或改写
            filterChain.doFilter(request, response);
        } finally {
            // 线程复用场景下必须清理，防线程池串数据
            MDC.remove("traceId");
        }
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
     * 无头或头不合法时生成本地 8 位短 ID。
     */
    private String resolveTraceId(HttpServletRequest request) {
        String header = request.getHeader(TRACE_HEADER);
        if (isLegalTraceId(header)) {
            return header;
        }
        return UUID.randomUUID().toString().replace("-", "")
                .substring(0, SHORT_ID_LENGTH);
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
