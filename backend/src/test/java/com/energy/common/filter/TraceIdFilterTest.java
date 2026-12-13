package com.energy.common.filter;

import ch.qos.logback.classic.Level;
import com.energy.common.config.TenantContextInterceptor;
import com.energy.common.logging.CapturedLogs;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TraceIdFilterTest {
    private static final String SPAN_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @AfterEach void clean() { MDC.clear(); }

    @Test void spanIsAuthoritativeAndOriginalMdcIsRestored() throws Exception {
        Tracer tracer = mock(Tracer.class);
        Span span = mock(Span.class);
        TraceContext context = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(context);
        when(context.traceId()).thenReturn(SPAN_TRACE_ID);
        Map<String, String> original = Map.of("traceId", "outer-trace", "spanId", "outer-span",
                "tenantId", "stale-tenant", "userId", "stale-user", "custom", "retained");
        MDC.setContextMap(original);
        var request = new MockHttpServletRequest("GET", "/api/alert/rules");
        request.addHeader(TraceIdFilter.TRACE_HEADER, "untrusted-upstream");
        var response = new MockHttpServletResponse();
        try (var logs = new CapturedLogs(TraceIdFilter.class)) {
            new TraceIdFilter(provider(tracer)).doFilter(request, response, (rq, rs) -> {
                assertEquals(SPAN_TRACE_ID, MDC.get("traceId"));
                assertNull(MDC.get("tenantId"));
                assertNull(MDC.get("userId"));
                rq.setAttribute(TenantContextInterceptor.MDC_TENANT_ATTR, 42L);
                rq.setAttribute(TenantContextInterceptor.MDC_USER_ATTR, 7L);
                MDC.put("chain-only", "must disappear");
            });
            var event = logs.single("event=http.request.completed");
            assertEquals(SPAN_TRACE_ID, event.getMDCPropertyMap().get("traceId"));
            assertEquals("42", event.getMDCPropertyMap().get("tenantId"));
            assertEquals("7", event.getMDCPropertyMap().get("userId"));
        }
        assertEquals(SPAN_TRACE_ID, response.getHeader(TraceIdFilter.TRACE_HEADER));
        assertEquals(original, MDC.getCopyOfContextMap());
    }

    @Test void legalHeaderPropagatesAndIllegalOrMissingHeadersGenerateFull32Hex() throws Exception {
        for (String header : new String[]{null, "bad\nvalue", "gw|INFO|forged", "contains space", "x".repeat(65), "gw-abc_123.4"}) {
            var request = new MockHttpServletRequest("GET", "/api/alert/rules");
            if (header != null) request.addHeader(TraceIdFilter.TRACE_HEADER, header);
            var response = new MockHttpServletResponse();
            new TraceIdFilter(provider(null)).doFilter(request, response,
                    (rq, rs) -> assertEquals(response.getHeader(TraceIdFilter.TRACE_HEADER), MDC.get("traceId")));
            String id = response.getHeader(TraceIdFilter.TRACE_HEADER);
            if ("gw-abc_123.4".equals(header)) assertEquals(header, id);
            else assertTrue(id.matches("[0-9a-f]{32}"), id);
            assertNull(MDC.get("traceId"));
        }
    }

    @ParameterizedTest
    @CsvSource({"/api/auth/login,200,INFO", "/api/auth/login,401,WARN", "/api/auth/login,503,ERROR",
            "/api/devices/telemetry,200,DEBUG", "/api/devices/telemetry,400,WARN", "/api/devices/telemetry,500,ERROR"})
    void completionHasCorrectSeverityWithoutRequestSecrets(String path, int status, String level) throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.setQueryString("password=QUERY_SECRET");
        request.setContent("{\"password\":\"BODY_SECRET\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        request.addHeader("Authorization", "Bearer AUTHORIZATION_SECRET");
        var response = new MockHttpServletResponse();
        try (var logs = new CapturedLogs(TraceIdFilter.class)) {
            new TraceIdFilter(provider(null)).doFilter(request, response, (rq, rs) -> response.setStatus(status));
            var event = logs.single("event=http.request.completed");
            assertEquals(Level.toLevel(level), event.getLevel());
            assertTrue(event.getFormattedMessage().contains("httpStatus=" + status));
            String visible = event.getFormattedMessage() + event.getMDCPropertyMap();
            for (String secret : new String[]{"QUERY_SECRET", "BODY_SECRET", "AUTHORIZATION_SECRET", "password", "Authorization"}) {
                assertFalse(visible.contains(secret), visible);
            }
        }
    }

    @Test void escapedChainFailureRetainsThrowableAndDoesNotClaimCompletion() {
        var failure = new ServletException("filter failed", new IllegalStateException("root sentinel"));
        MDC.put("traceId", "outer");
        try (var logs = new CapturedLogs(TraceIdFilter.class)) {
            assertSame(failure, assertThrows(ServletException.class, () -> new TraceIdFilter(provider(null)).doFilter(
                    new MockHttpServletRequest("GET", "/api/fail"), new MockHttpServletResponse(),
                    (rq, rs) -> { throw failure; })));
            var event = logs.single("event=http.request.chain.failed");
            assertEquals(Level.ERROR, event.getLevel());
            assertNotNull(event.getThrowableProxy());
            assertEquals("root sentinel", event.getThrowableProxy().getCause().getMessage());
            assertEquals(1, logs.events().size());
        }
        assertEquals(Map.of("traceId", "outer"), MDC.getCopyOfContextMap());
    }

    @Test void asyncHandoffAndRedispatchScopeDoNotFalselyClaimCompleted() throws Exception {
        var filter = new TraceIdFilter(provider(null));
        var request = new MockHttpServletRequest("GET", "/api/stream");
        request.setAsyncSupported(true);
        var response = new MockHttpServletResponse();
        MDC.put("outer", "original-request-thread");
        try (var logs = new CapturedLogs(TraceIdFilter.class)) {
            filter.doFilter(request, response, (rq, rs) -> {
                rq.setAttribute(TenantContextInterceptor.MDC_TENANT_ATTR, 42L);
                rq.setAttribute(TenantContextInterceptor.MDC_USER_ATTR, 7L);
                rq.startAsync();
            });
            String trace = response.getHeader(TraceIdFilter.TRACE_HEADER);
            assertNotNull(logs.single("event=http.request.async.started"));
            assertEquals(Map.of("outer", "original-request-thread"), MDC.getCopyOfContextMap());
            request.setAsyncStarted(false);
            request.setDispatcherType(DispatcherType.ASYNC);
            MDC.setContextMap(Map.of("outer", "redispatch-thread", "tenantId", "stale"));
            filter.doFilter(request, response, (rq, rs) -> {
                assertEquals(trace, MDC.get("traceId"));
                assertEquals("42", MDC.get("tenantId"));
                assertEquals("7", MDC.get("userId"));
            });
            assertEquals(trace, logs.single("event=http.request.async.dispatched").getMDCPropertyMap().get("traceId"));
            assertEquals(Map.of("outer", "redispatch-thread", "tenantId", "stale"), MDC.getCopyOfContextMap());
            assertTrue(logs.events().stream().noneMatch(e -> e.getFormattedMessage().contains("event=http.request.completed")));
        }
    }

    @Test void containerErrorRedispatchSkipsFilterAndCannotDuplicateFailureSummary() throws Exception {
        var filter = new TraceIdFilter(provider(null));
        var request = new MockHttpServletRequest("GET", "/api/fail");
        var response = new MockHttpServletResponse();
        MDC.put("outer", "original");
        try (var logs = new CapturedLogs(TraceIdFilter.class)) {
            assertThrows(ServletException.class, () -> filter.doFilter(request, response,
                    (rq, rs) -> { throw new ServletException("escaped"); }));
            request.setDispatcherType(DispatcherType.ERROR);
            request.setAttribute(jakarta.servlet.RequestDispatcher.ERROR_REQUEST_URI, "/api/fail");
            filter.doFilter(request, response, (rq, rs) -> assertEquals(Map.of("outer", "original"), MDC.getCopyOfContextMap()));
            assertEquals(1, logs.events().size());
            assertNotNull(logs.single("event=http.request.chain.failed"));
            assertEquals(Map.of("outer", "original"), MDC.getCopyOfContextMap());
        }
    }

    @Test void healthAndStaticRequestsDoNotEmitCompletionLogs() throws Exception {
        try (var logs = new CapturedLogs(TraceIdFilter.class)) {
            for (String path : new String[]{"/actuator/health", "/doc.html", "/assets/app.js"}) {
                new TraceIdFilter(provider(null)).doFilter(new MockHttpServletRequest("GET", path),
                        new MockHttpServletResponse(), (rq, rs) -> {});
            }
            assertTrue(logs.events().isEmpty());
        }
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<Tracer> provider(Tracer tracer) {
        ObjectProvider<Tracer> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(tracer);
        return provider;
    }
}
