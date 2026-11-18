package com.energy.common.logging;

import ch.qos.logback.classic.Level;
import com.energy.common.exception.BusinessException;
import com.energy.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class ExceptionLoggingTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test void serverBusinessFailureRetainsStackButExpectedRejectionDoesNot() {
        try (var logs = new CapturedLogs(GlobalExceptionHandler.class)) {
            var server = new BusinessException(500, "serialization failed");
            assertEquals(500, handler.handleBusiness(server).getCode());
            var failed = logs.single("event=req.business.failed");
            assertEquals(Level.ERROR, failed.getLevel());
            assertEquals(server.getMessage(), failed.getThrowableProxy().getMessage());
            assertEquals(422, handler.handleBusiness(new BusinessException(422, "configuration missing")).getCode());
            var rejected = logs.single("event=req.business.rejected");
            assertEquals(Level.WARN, rejected.getLevel());
            assertNull(rejected.getThrowableProxy());
        }
    }

    @Test void committedGenuineErrorIsErrorWithStackWhileActualDisconnectIsWarn() {
        var response = new MockHttpServletResponse();
        response.setCommitted(true);
        try (var logs = new CapturedLogs(GlobalExceptionHandler.class)) {
            assertNull(handler.handleOther(new IllegalStateException("render failed"), response));
            var committed = logs.single("event=req.error.after.commit");
            assertEquals(Level.ERROR, committed.getLevel());
            assertEquals("render failed", committed.getThrowableProxy().getMessage());
            assertNull(handler.handleOther(new RuntimeException("wrapper", new IOException("Broken pipe")), response));
            var aborted = logs.single("event=req.client.aborted");
            assertEquals(Level.WARN, aborted.getLevel());
            assertNull(aborted.getThrowableProxy());
        }
    }

    @Test void redisTypeInCauseChainIs503ButSqlTimeoutAndRedisMessageAloneAre500() {
        try (var logs = new CapturedLogs(GlobalExceptionHandler.class)) {
            var dependency = new RuntimeException("wrapped", new RedisConnectionFailureException("offline"));
            assertEquals(503, handler.handleOther(dependency, new MockHttpServletResponse()).getCode());
            var redis = logs.single("event=dependency.redis.unavailable");
            assertEquals(Level.ERROR, redis.getLevel());
            assertNotNull(redis.getThrowableProxy().getCause());
            assertEquals(500, handler.handleOther(new QueryTimeoutException("SQL timed out"), new MockHttpServletResponse()).getCode());
            assertEquals(500, handler.handleOther(new IOException("redis appears in text only"), new MockHttpServletResponse()).getCode());
            assertEquals(500, handler.handleOther(new IOException("transaction aborted"), new MockHttpServletResponse()).getCode());
            assertEquals(3, logs.events().stream().filter(e -> e.getFormattedMessage().contains("event=req.unhandled.error")
                    && e.getLevel() == Level.ERROR && e.getThrowableProxy() != null).count());
        }
    }
}
