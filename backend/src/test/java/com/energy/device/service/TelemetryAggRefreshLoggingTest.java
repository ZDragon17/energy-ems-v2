package com.energy.device.service;

import ch.qos.logback.classic.Level;
import com.energy.common.logging.CapturedLogs;
import com.energy.common.context.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TelemetryAggRefreshLoggingTest {
    @AfterEach void clear() { MDC.clear(); TenantContext.clear(); }

    @Test void queryFailureAndCompletionHaveScopedDistinctRunIdsAndPreserveOuterObservation() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new TelemetryAggRefreshService(jdbc, new com.energy.common.support.LeaseLock(null));
        var caller = Map.of("traceId", "outer-observation", "tenantId", "stale", "userId", "old-user");
        MDC.setContextMap(caller);
        TenantContext.setTenantId(999L);
        List<String> ids = new ArrayList<>();
        doAnswer(inv -> {
            assertEquals("outer-observation", MDC.get("traceId"));
            assertEquals("telemetry.aggregate.refresh", MDC.get("task"));
            assertNull(TenantContext.getTenantId());
            assertNull(MDC.get("tenantId"));
            assertNull(MDC.get("userId"));
            ids.add(MDC.get("runId"));
            if (ids.size() == 1) throw new QueryTimeoutException("aggregate SQL timed out");
            return null;
        }).when(jdbc).execute("SELECT refresh_telemetry_aggs()");
        try (var logs = new CapturedLogs(TelemetryAggRefreshService.class)) {
            service.refreshAggs();
            assertEquals(caller, MDC.getCopyOfContextMap());
            service.refreshAggs();
            assertEquals(caller, MDC.getCopyOfContextMap());
            assertEquals(2, ids.size());
            assertTrue(ids.stream().allMatch(id -> id.matches("[0-9a-f]{32}")));
            assertNotEquals(ids.getFirst(), ids.get(1));
            var failed = logs.single("event=telemetry.aggregate.refresh.failed");
            assertEquals(Level.ERROR, failed.getLevel());
            assertNotNull(failed.getThrowableProxy());
            assertEquals(ids.getFirst(), failed.getMDCPropertyMap().get("runId"));
            var completed = logs.single("event=telemetry.aggregate.refresh.completed");
            assertEquals(ids.get(1), completed.getMDCPropertyMap().get("runId"));
        }
    }
}
