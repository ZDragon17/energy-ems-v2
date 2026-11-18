package com.energy.common.logging;

import com.energy.common.context.TenantContext;
import com.energy.common.observability.LogContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LogContextTest {
    @AfterEach void clean() { MDC.clear(); TenantContext.clear(); }

    @Test void reusedWorkerRestoresOriginalMdcEvenWhenCapturedWorkThrowsAndNeverTransportsAuthorization() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            executor.submit(() -> MDC.setContextMap(Map.of("worker", "baseline"))).get(2, TimeUnit.SECONDS);
            MDC.setContextMap(Map.of("traceId", "request", "tenantId", "42"));
            TenantContext.setTenantId(42L);
            Runnable captured = LogContext.wrap(() -> {
                assertEquals(Map.of("traceId", "request", "tenantId", "42"), MDC.getCopyOfContextMap());
                assertNull(TenantContext.getTenantId(), "diagnostic transport must not grant tenant authority");
                MDC.put("leak", "forbidden");
                throw new IllegalStateException("work failed");
            });
            MDC.put("traceId", "changed-after-submission");
            var failed = executor.submit(captured);
            assertThrows(java.util.concurrent.ExecutionException.class, () -> failed.get(2, TimeUnit.SECONDS));
            assertEquals(Map.of("worker", "baseline"), executor.submit(MDC::getCopyOfContextMap).get(2, TimeUnit.SECONDS));
        }
    }

    @Test void taskCreatesUniqueRunIdPreservesTraceAndRestoresAllCallerFields() {
        Map<String, String> caller = Map.of("traceId", "observation", "tenantId", "42", "userId", "7",
                "path", "/api/request", "httpMethod", "POST", "runId", "outer-run", "task", "outer-task");
        MDC.setContextMap(caller);
        String previousRun;
        try (var ignored = LogContext.task("first")) {
            previousRun = MDC.get("runId");
            assertTrue(previousRun.matches("[0-9a-f]{32}"));
            assertEquals("observation", MDC.get("traceId"));
            assertNull(MDC.get("tenantId"));
            assertNull(MDC.get("userId"));
            assertNull(MDC.get("path"));
            assertNull(MDC.get("httpMethod"));
        }
        assertEquals(caller, MDC.getCopyOfContextMap());
        try (var ignored = LogContext.task("second")) { assertNotEquals(previousRun, MDC.get("runId")); }
        assertEquals(caller, MDC.getCopyOfContextMap());
    }
}
