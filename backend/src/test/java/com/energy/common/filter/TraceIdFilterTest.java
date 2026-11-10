package com.energy.common.filter;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link TraceIdFilter}：有追踪上下文时回写 span traceId（与日志一致、不碰 MDC）；
 * 无追踪上下文时透传/生成短 ID 写 MDC 并清理。
 */
class TraceIdFilterTest {

    private static final String SPAN_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Test
    void 有当前span时响应头回写span的traceId且不改写MDC() throws Exception {
        Tracer tracer = mock(Tracer.class);
        Span span = mock(Span.class);
        TraceContext ctx = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(ctx);
        when(ctx.traceId()).thenReturn(SPAN_TRACE_ID);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/alert/rules");
        req.addHeader(TraceIdFilter.TRACE_HEADER, "upstream-legacy-id");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        AtomicReference<String> mdcInChain = new AtomicReference<>("unset");

        new TraceIdFilter(provider(tracer)).doFilter(req, resp, (rq, rs) -> mdcInChain.set(MDC.get("traceId")));

        assertEquals(SPAN_TRACE_ID, resp.getHeader(TraceIdFilter.TRACE_HEADER));
        assertNull(mdcInChain.get(), "MDC 由 tracing 写入，本过滤器不应再写一份");
    }

    @Test
    void 无追踪上下文时透传合法上游头_写MDC并在结束后清理() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/alert/rules");
        req.addHeader(TraceIdFilter.TRACE_HEADER, "gw-abc123");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        AtomicReference<String> mdcInChain = new AtomicReference<>();

        new TraceIdFilter(provider(null)).doFilter(req, resp, (rq, rs) -> mdcInChain.set(MDC.get("traceId")));

        assertEquals("gw-abc123", resp.getHeader(TraceIdFilter.TRACE_HEADER));
        assertEquals("gw-abc123", mdcInChain.get());
        assertNull(MDC.get("traceId"), "请求结束必须清理 MDC");
    }

    @Test
    void 无追踪上下文且上游头非法时生成8位短ID() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/alert/rules");
        req.addHeader(TraceIdFilter.TRACE_HEADER, "bad\nvalue");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        new TraceIdFilter(provider(null)).doFilter(req, resp, (rq, rs) -> { });

        String id = resp.getHeader(TraceIdFilter.TRACE_HEADER);
        assertEquals(8, id.length());
        assertTrue(id.matches("[0-9a-f]{8}"));

        // 日志字段分隔符 | 与空格同样拒收，防日志解析错位
        MockHttpServletRequest piped = new MockHttpServletRequest("GET", "/api/alert/rules");
        piped.addHeader(TraceIdFilter.TRACE_HEADER, "gw|INFO|forged");
        MockHttpServletResponse pipedResp = new MockHttpServletResponse();
        new TraceIdFilter(provider(null)).doFilter(piped, pipedResp, (rq, rs) -> { });
        assertTrue(pipedResp.getHeader(TraceIdFilter.TRACE_HEADER).matches("[0-9a-f]{8}"));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<Tracer> provider(Tracer tracer) {
        ObjectProvider<Tracer> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(tracer);
        return p;
    }
}
