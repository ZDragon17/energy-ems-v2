package com.energy.common.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * TraceId 链路追踪过滤器：为每个请求生成或透传追踪 ID，写入 MDC 供日志 pattern 输出。
 *
 * <p>注册顺序最高，保证在 Sa-Token 等后续过滤器/拦截器抛出的日志都带上 traceId。
 * 只写 MDC、不碰业务逻辑与响应体；请求结束后必须清理 MDC，
 * 否则容器线程复用会把上一个请求的 traceId 串到无关日志里。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    /** 网关/前端透传的请求头名 */
    private static final String TRACE_HEADER = "X-Trace-Id";

    /** 短 ID 长度：UUID 去横线后截取前 8 位 */
    private static final int SHORT_ID_LENGTH = 8;

    /** 透传 ID 最大长度：防止恶意超长请求头撑爆日志行 */
    private static final int MAX_HEADER_LENGTH = 64;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            MDC.put("traceId", resolveTraceId(request));
            // 异常继续上抛交给全局处理器，本过滤器不做任何吞没或改写
            filterChain.doFilter(request, response);
        } finally {
            // 线程复用场景下必须清理，防线程池串数据
            MDC.remove("traceId");
        }
    }

    /**
     * 解析本次请求的 traceId：优先复用上游透传的 X-Trace-Id（跨服务串链路），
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
     * 头合法性校验：只接受可见 ASCII 且不含换行符的值（防日志伪造/注入）。
     */
    private boolean isLegalTraceId(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_HEADER_LENGTH) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }
}
