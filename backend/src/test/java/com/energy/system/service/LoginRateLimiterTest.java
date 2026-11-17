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
 * {@link LoginRateLimiter} 单元测试（纯 Mockito，不连真实 Redis）。
 *
 * <p>覆盖三层：账号+IP 5 次、单 IP 跨账号 20 次、账号全局 30 次仅放行常用 IP；
 * 重点回归「别人输错 5 次不能锁死真用户」——计数按 IP 隔离。</p>
 */
@ExtendWith(MockitoExtension.class)
class LoginRateLimiterTest {

    private static final String IP = "1.1.1.1";
    private static final String OTHER_IP = "2.2.2.2";
    private static final String USER_IP_KEY = "login:fail:admin:" + IP;
    private static final String IP_KEY = "login:ipfail:" + IP;
    private static final String USER_KEY = "login:ufail:admin";
    private static final String KNOWN_KEY = "login:known:admin:" + IP;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @InjectMocks
    private LoginRateLimiter limiter;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
    }

    @Test
    @DisplayName("第 1 层：同账号同 IP 失败达 5 → 拒绝")
    void should_block_when_userIpFailsReachMax() {
        when(valueOps.get(USER_IP_KEY)).thenReturn("5");

        assertThrows(BusinessException.class, () -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("第 1 层：失败 4 次未达阈值 → 放行")
    void should_pass_when_userIpFailsBelowMax() {
        when(valueOps.get(USER_IP_KEY)).thenReturn("4");

        assertDoesNotThrow(() -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("防锁人：攻击者 IP 已被锁，真用户从另一 IP 登录不受影响")
    void should_notLockRealUser_when_attackerIpBlocked() {
        // 攻击者 IP 的 (账号+IP) 计数达标；真用户 IP 无任何记录
        lenient().when(valueOps.get("login:fail:admin:" + OTHER_IP)).thenReturn("5");

        assertDoesNotThrow(() -> limiter.checkBlocked("admin", IP));
        assertThrows(BusinessException.class, () -> limiter.checkBlocked("admin", OTHER_IP));
    }

    @Test
    @DisplayName("第 2 层：单 IP 跨账号失败达 20 → 该 IP 拒绝，即便当前账号无记录")
    void should_block_when_ipFailsReachMax() {
        when(valueOps.get(IP_KEY)).thenReturn("20");

        assertThrows(BusinessException.class, () -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("第 2 层：单 IP 失败 19 次 → 放行")
    void should_pass_when_ipFailsBelowMax() {
        when(valueOps.get(IP_KEY)).thenReturn("19");

        assertDoesNotThrow(() -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("第 3 层：账号全局失败达 30 且 IP 非常用 → 拒绝")
    void should_block_unknownIp_when_userGlobalFailsReachMax() {
        when(valueOps.get(USER_KEY)).thenReturn("30");
        when(redisTemplate.hasKey(KNOWN_KEY)).thenReturn(false);

        assertThrows(BusinessException.class, () -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("第 3 层：账号全局失败达 30 但 IP 是常用 IP → 放行（真用户不被爆破拖累）")
    void should_pass_knownIp_when_userGlobalFailsReachMax() {
        when(valueOps.get(USER_KEY)).thenReturn("30");
        when(redisTemplate.hasKey(KNOWN_KEY)).thenReturn(true);

        assertDoesNotThrow(() -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("第 3 层：账号全局失败 29 → 不进入降级，不查常用 IP")
    void should_notDegrade_when_userGlobalFailsBelowMax() {
        when(valueOps.get(USER_KEY)).thenReturn("29");

        assertDoesNotThrow(() -> limiter.checkBlocked("admin", IP));
        verify(redisTemplate, never()).hasKey(KNOWN_KEY);
    }

    @Test
    @DisplayName("Redis 读取异常 → fail-open 放行")
    void should_failOpen_when_redisThrows() {
        when(valueOps.get(IP_KEY)).thenThrow(new RuntimeException("redis down"));
        when(valueOps.get(USER_IP_KEY)).thenThrow(new RuntimeException("redis down"));
        when(valueOps.get(USER_KEY)).thenThrow(new RuntimeException("redis down"));

        assertDoesNotThrow(() -> limiter.checkBlocked("admin", IP));
    }

    @Test
    @DisplayName("记录失败：三层首次自增均设过期（60s / 60s / 10min）")
    void should_setExpiry_onFirstFailure() {
        when(valueOps.increment(USER_IP_KEY)).thenReturn(1L);
        when(valueOps.increment(IP_KEY)).thenReturn(1L);
        when(valueOps.increment(USER_KEY)).thenReturn(1L);

        limiter.recordFailure("admin", IP);

        verify(redisTemplate).expire(USER_IP_KEY, Duration.ofSeconds(60));
        verify(redisTemplate).expire(IP_KEY, Duration.ofSeconds(60));
        verify(redisTemplate).expire(USER_KEY, Duration.ofMinutes(10));
    }

    @Test
    @DisplayName("记录失败：窗口内后续失败 → 不续期")
    void should_notRenewExpiry_onSubsequentFailure() {
        when(valueOps.increment(USER_IP_KEY)).thenReturn(3L);
        when(valueOps.increment(IP_KEY)).thenReturn(7L);
        when(valueOps.increment(USER_KEY)).thenReturn(12L);

        limiter.recordFailure("admin", IP);

        verify(redisTemplate, never()).expire(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(Duration.class));
    }

    @Test
    @DisplayName("记录失败：EXPIRE 失败 → 删除该计数 key 防永久封禁，其余层照常计数")
    void should_deleteKey_whenExpireFails() {
        when(valueOps.increment(USER_IP_KEY)).thenReturn(1L);
        when(redisTemplate.expire(USER_IP_KEY, Duration.ofSeconds(60))).thenThrow(new RuntimeException("boom"));
        when(valueOps.increment(IP_KEY)).thenReturn(5L);
        when(valueOps.increment(USER_KEY)).thenReturn(5L);

        limiter.recordFailure("admin", IP);

        verify(redisTemplate).delete(USER_IP_KEY);
        verify(valueOps).increment(IP_KEY);
        verify(valueOps).increment(USER_KEY);
    }

    @Test
    @DisplayName("登录成功：清「账号+IP」计数并登记常用 IP 30 天；不清 IP/账号全局计数")
    void should_resetAndRememberIp_onSuccess() {
        limiter.recordSuccess("admin", IP);

        verify(redisTemplate).delete(USER_IP_KEY);
        verify(valueOps).set(KNOWN_KEY, "1", Duration.ofDays(30));
        verify(redisTemplate, never()).delete(IP_KEY);
        verify(redisTemplate, never()).delete(USER_KEY);
    }

    @Test
    @DisplayName("空用户名：检查、记录、成功登记均直接跳过，不触 Redis")
    void should_skip_when_usernameBlank() {
        limiter.checkBlocked(" ", IP);
        limiter.recordFailure(null, IP);
        limiter.recordSuccess("", IP);

        verify(redisTemplate, never()).delete(USER_IP_KEY);
        verify(valueOps, never()).increment(IP_KEY);
    }
}
