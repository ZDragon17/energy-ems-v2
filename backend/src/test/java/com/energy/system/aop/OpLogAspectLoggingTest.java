package com.energy.system.aop;

import ch.qos.logback.classic.Level;
import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.logging.CapturedLogs;
import com.energy.system.entity.SysOperationLog;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.service.ISysOperationLogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OpLogAspectLoggingTest {
    @AfterEach void clean() { MDC.clear(); }

    @Test void boundedQueueRejectsWithErrorAndCloseFlushesAcceptedRecords() throws Throwable {
        var service = mock(ISysOperationLogService.class);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var saved = new AtomicInteger();
        when(service.save(any(SysOperationLog.class))).thenAnswer(inv -> {
            entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS), "test must release blocked audit save");
            saved.incrementAndGet();
            return true;
        });
        var aspect = new OpLogAspect(service, mock(SysUserMapper.class), new ObjectMapper(), 1);
        try (var logs = new CapturedLogs(OpLogAspect.class); var stp = mockStatic(StpUtil.class)) {
            assertEquals("result", aspect.aroundDefaultWrite(point()));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            aspect.aroundDefaultWrite(point()); // the only queue slot
            aspect.aroundDefaultWrite(point()); // deterministic rejection
            var event = logs.single("event=audit.write.dropped");
            assertEquals(Level.ERROR, event.getLevel());
            assertTrue(event.getFormattedMessage().contains("reason=queue-full"));
            assertTrue(event.getFormattedMessage().contains("droppedTotal=1"));
            assertTrue(logs.events().stream().noneMatch(e -> e.getFormattedMessage().contains("event=audit.build.failed")));
            release.countDown();
            aspect.close();
            assertEquals(2, saved.get(), "close must drain both accepted writes before returning");
            verify(service, times(2)).save(any(SysOperationLog.class));
        } finally {
            release.countDown();
            aspect.close();
        }
    }

    @Test void workerCapturesEachSubmissionMdcAndReportsFalseAndThrownSavesWithoutParameters() throws Throwable {
        var service = mock(ISysOperationLogService.class);
        List<Map<String, String>> snapshots = new ArrayList<>();
        List<String> threads = new ArrayList<>();
        var calls = new AtomicInteger();
        when(service.save(any(SysOperationLog.class))).thenAnswer(inv -> {
            snapshots.add(MDC.getCopyOfContextMap());
            threads.add(Thread.currentThread().getName());
            MDC.put("worker-contamination", "must not reach next task");
            if (calls.incrementAndGet() == 1) return false;
            throw new IllegalStateException("database write sentinel");
        });
        var aspect = new OpLogAspect(service, mock(SysUserMapper.class), new ObjectMapper(), 2);
        try (var logs = new CapturedLogs(OpLogAspect.class); var stp = mockStatic(StpUtil.class)) {
            MDC.setContextMap(Map.of("traceId", "request-one", "tenantId", "42", "userId", "7"));
            aspect.aroundDefaultWrite(point(Map.of("password", "PARAM_SECRET")));
            MDC.setContextMap(Map.of("traceId", "request-two"));
            aspect.aroundDefaultWrite(point(Map.of("password", "SECOND_PARAM_SECRET")));
            aspect.close();
            assertEquals(2, calls.get());
            assertEquals(Map.of("traceId", "request-one", "tenantId", "42", "userId", "7"), snapshots.getFirst());
            assertEquals(Map.of("traceId", "request-two"), snapshots.get(1));
            assertEquals(List.of("op-log-writer", "op-log-writer"), threads);
            assertEquals(Map.of("traceId", "request-two"), MDC.getCopyOfContextMap());
            var noSave = logs.single("reason=save-returned-false");
            assertEquals(Level.ERROR, noSave.getLevel());
            assertEquals("request-one", noSave.getMDCPropertyMap().get("traceId"));
            var thrown = logs.events().stream().filter(e -> e.getThrowableProxy() != null).findFirst().orElseThrow();
            assertEquals(Level.ERROR, thrown.getLevel());
            assertEquals("database write sentinel", thrown.getThrowableProxy().getMessage());
            assertEquals("request-two", thrown.getMDCPropertyMap().get("traceId"));
            assertTrue(logs.events().stream().noneMatch(e -> e.getFormattedMessage().contains("PARAM_SECRET")));
        } finally { aspect.close(); }
    }

    @Test void nestedMapsListsAndPojoMaskCredentialNamesCaseInsensitivelyWithoutMutatingInput() throws Throwable {
        var service = mock(ISysOperationLogService.class);
        List<SysOperationLog> saved = new ArrayList<>();
        when(service.save(any(SysOperationLog.class))).thenAnswer(inv -> { saved.add(inv.getArgument(0)); return true; });
        var aspect = new OpLogAspect(service, mock(SysUserMapper.class), new ObjectMapper(), 1);
        var input = Map.of("safe", "visible", "nested", List.of(Map.of("AUTHORIZATION", "AUTH_SECRET",
                "aPi_KeY", "KEY_SECRET", "refresh-token", "REFRESH_SECRET")), "dto", new Credentials("POJO_SECRET", "ordinary"));
        try (var stp = mockStatic(StpUtil.class)) {
            aspect.aroundDefaultWrite(point(input));
            aspect.close();
            assertEquals(1, saved.size());
            String json = saved.getFirst().getParams();
            assertTrue(json.contains("visible"));
            assertTrue(json.contains("ordinary"));
            for (String secret : List.of("AUTH_SECRET", "KEY_SECRET", "REFRESH_SECRET", "POJO_SECRET")) assertFalse(json.contains(secret), json);
            var tree = new ObjectMapper().readTree(json);
            assertEquals("******", tree.at("/0/nested/0/AUTHORIZATION").asText());
            assertEquals("******", tree.at("/0/nested/0/aPi_KeY").asText());
            assertEquals("******", tree.at("/0/nested/0/refresh-token").asText());
            assertEquals("******", tree.at("/0/dto/PaSsWoRd").asText());
            assertTrue(input.toString().contains("AUTH_SECRET"), "masking must not modify business arguments");
        } finally { aspect.close(); }
    }

    @Test void businessExceptionIsRethrownWhileItsFailedActionIsStillAudited() throws Throwable {
        var service = mock(ISysOperationLogService.class);
        List<SysOperationLog> saved = new ArrayList<>();
        when(service.save(any(SysOperationLog.class))).thenAnswer(inv -> { saved.add(inv.getArgument(0)); return true; });
        var aspect = new OpLogAspect(service, mock(SysUserMapper.class), new ObjectMapper(), 1);
        var point = point();
        var failure = new IllegalArgumentException("rejected");
        when(point.proceed()).thenThrow(failure);
        try (var stp = mockStatic(StpUtil.class)) {
            assertSame(failure, assertThrows(IllegalArgumentException.class, () -> aspect.aroundDefaultWrite(point)));
            aspect.close();
            assertTrue(saved.getFirst().getAction().contains("失败"));
        } finally { aspect.close(); }
    }

    public record Credentials(String PaSsWoRd, String label) {}
    public static class Endpoint { public void write() {} }

    private ProceedingJoinPoint point(Object... args) throws Throwable {
        var point = mock(ProceedingJoinPoint.class);
        var signature = mock(MethodSignature.class);
        when(point.getSignature()).thenReturn(signature);
        when(signature.getDeclaringType()).thenReturn(Endpoint.class);
        when(signature.getName()).thenReturn("write");
        when(signature.getMethod()).thenReturn(Endpoint.class.getMethod("write"));
        when(point.getArgs()).thenReturn(args);
        when(point.proceed()).thenReturn("result");
        return point;
    }
}
