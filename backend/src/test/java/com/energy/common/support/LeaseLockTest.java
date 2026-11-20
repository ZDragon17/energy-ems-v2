package com.energy.common.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LeaseLockTest {

    private static final String KEY = "energy:lease:test";
    private static final Duration TTL = Duration.ofSeconds(3);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final LeaseLock lock = new LeaseLock(redis);
    private final Runnable task = mock(Runnable.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);

    @BeforeEach
    void setup() {
        when(redis.opsForValue()).thenReturn(values);
    }

    @Test
    void skipsWhenLeaseIsHeld() {
        when(values.setIfAbsent(eq(KEY), anyString(), eq(TTL))).thenReturn(false);
        assertFalse(lock.tryWithLease(KEY, TTL, task));
        verifyNoInteractions(task);
        verify(redis, never()).execute(any(RedisScript.class), anyList(), anyString());
    }

    @Test
    void redisFailureStillRunsTask() {
        when(values.setIfAbsent(eq(KEY), anyString(), eq(TTL)))
                .thenThrow(new RedisConnectionFailureException("unavailable"));
        assertTrue(lock.tryWithLease(KEY, TTL, task));
        verify(task).run();
    }

    @Test
    void releasesWithAcquisitionTokenEvenIfTaskThrows() {
        when(values.setIfAbsent(eq(KEY), anyString(), eq(TTL))).thenAnswer(invocation -> {
            String token = invocation.getArgument(1);
            doThrow(new IllegalStateException("boom")).when(task).run();
            when(redis.execute(any(RedisScript.class), eq(List.of(KEY)), eq(token))).thenReturn(1L);
            return true;
        });
        assertThrows(IllegalStateException.class, () -> lock.tryWithLease(KEY, TTL, task));
        var token = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(values).setIfAbsent(eq(KEY), token.capture(), eq(TTL));
        verify(redis).execute(any(RedisScript.class), eq(List.of(KEY)), eq(token.getValue()));
    }
}
