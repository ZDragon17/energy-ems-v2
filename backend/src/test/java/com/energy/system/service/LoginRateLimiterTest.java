package com.energy.system.service;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link LoginRateLimiter} 单元测试。
 *
 * <p>纯 Mockito，mock {@link StringRedisTemplate}，不连真实 Redis。
 * 覆盖：5 次失败触发封锁、阈值内放行、成功清零、首次失败设过期、
 * 窗口内后续失败不续期、空用户名直接放行。</p>
 */
@ExtendWith(MockitoExtension.class)
class LoginRateLimiterTest {

    private static final String KEY = "login:fail:admin";

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @InjectMocks
    private LoginRateLimiter loginRateLimiter;

    @BeforeEach
    void setUp() {
        // reset 路径不经过 opsForValue，公共 stub 用 lenient 避免严格模式误报
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
    }

    @Test
    @DisplayName("窗口内失败计数达 5 → checkBlocked 抛 BusinessException")
    void should_throw_when_failCountReachedMax() {
        when(valueOps.get(KEY)).thenReturn("5");

        assertThrows(BusinessException.class, () -> loginRateLimiter.checkBlocked("admin"));
    }

    @Test
    @DisplayName("失败计数 4（未达阈值）→ checkBlocked 放行")
    void should_pass_when_failCountBelowMax() {
        when(valueOps.get(KEY)).thenReturn("4");

        assertDoesNotThrow(() -> loginRateLimiter.checkBlocked("admin"));
    }

    @Test
    @DisplayName("无失败记录（key 不存在）→ checkBlocked 放行")
    void should_pass_when_noFailRecord() {
        when(valueOps.get(KEY)).thenReturn(null);

        assertDoesNotThrow(() -> loginRateLimiter.checkBlocked("admin"));
    }

    @Test
    @DisplayName("记录失败：首次自增返回 1 → 设置 60 秒过期")
    void should_setExpiry_onFirstFailure() {
        when(valueOps.increment(KEY)).thenReturn(1L);

        loginRateLimiter.recordFailure("admin");

        verify(redisTemplate).expire(KEY, Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("记录失败：窗口内后续失败（自增返回 3）→ 不续期")
    void should_notRenewExpiry_onSubsequentFailure() {
        when(valueOps.increment(KEY)).thenReturn(3L);

        loginRateLimiter.recordFailure("admin");

        verify(redisTemplate, never()).expire(KEY, Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("登录成功 → 删除失败计数 key")
    void should_deleteKey_onLoginSuccess() {
        loginRateLimiter.reset("admin");

        verify(redisTemplate).delete(KEY);
    }

    @Test
    @DisplayName("空用户名：检查、记录、清零均直接跳过，不触 Redis")
    void should_skip_when_usernameBlank() {
        loginRateLimiter.checkBlocked(" ");
        loginRateLimiter.recordFailure(null);
        loginRateLimiter.reset("");

        verify(redisTemplate, never()).delete(KEY);
    }
}
