package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 登录三层限流端到端：用 X-Real-IP 模拟不同客户端（测试请求来自回环地址，按 ClientIp 规则采信该头）。
 *
 * <p>重点回归「别人输错不能锁死真用户」与「分布式爆破期间常用 IP 仍可登录」。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class LoginRateLimitIT extends AccessITBase {

    private static final String USER = "demo_ops";
    private static final String GOOD = "admin123";

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    @AfterEach
    void clearLimiterKeys() {
        Set<String> keys = redis.keys("login:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    private ResponseEntity<Map> loginFrom(String ip, String username, String password) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("X-Real-IP", ip);
        return restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), h), Map.class);
    }

    private void failTimes(String ip, String username, int n) {
        for (int i = 0; i < n; i++) {
            int c = code(loginFrom(ip, username, "bad-password"));
            assertNotEquals(0, c);
            assertNotEquals(429, c, "第 " + (i + 1) + " 次失败尚不应被限流");
        }
    }

    @Test
    @DisplayName("第 1 层：攻击者 IP 连错 5 次被锁（含正确密码也拒），真用户另一 IP 照常登录")
    void attackerLockedButRealUserUnaffected() {
        failTimes("10.9.1.1", USER, 5);

        assertEquals(429, code(loginFrom("10.9.1.1", USER, GOOD)), "攻击者 IP 第 6 次应被拒");
        assertEquals(0, code(loginFrom("10.9.1.2", USER, GOOD)), "真用户从另一 IP 不受影响");
    }

    @Test
    @DisplayName("第 2 层：单 IP 对不同账号喷密码累计 20 次后整 IP 被拒")
    void ipWideCeilingBlocksUsernameHopping() {
        for (int i = 0; i < 20; i++) {
            // 每次换一个不存在的用户名，绕开第 1 层的「账号+IP」计数
            assertNotEquals(429, code(loginFrom("10.9.2.1", "ghost" + i, "x")));
        }

        assertEquals(429, code(loginFrom("10.9.2.1", USER, GOOD)), "该 IP 已被整体封禁");
        assertEquals(0, code(loginFrom("10.9.2.2", USER, GOOD)), "其他 IP 不受影响");
    }

    @Test
    @DisplayName("第 3 层：账号遭分布式爆破（30 次）后仅常用 IP 可登录，陌生 IP 被拒")
    void distributedAttackDegradesToKnownIpsOnly() {
        assertEquals(0, code(loginFrom("10.9.3.1", USER, GOOD)), "先从常用 IP 成功登录一次，登记常用 IP");

        // 30 个不同 IP 各错一次：第 1、2 层都不会触发，只累加账号全局计数
        for (int i = 0; i < 30; i++) {
            assertNotEquals(429, code(loginFrom("10.9.4." + (i + 1), USER, "bad-password")));
        }

        assertEquals(429, code(loginFrom("10.9.5.1", USER, GOOD)), "陌生 IP 在降级期被拒");
        assertEquals(0, code(loginFrom("10.9.3.1", USER, GOOD)), "常用 IP 仍可登录");
    }

    @Test
    @DisplayName("计数 key 由原子脚本写入：自增即带过期，窗口内再失败不续期")
    void counterKeysAlwaysCarryTtl() {
        failTimes("10.9.6.1", USER, 2);

        for (String key : new String[]{"login:fail:" + USER + ":10.9.6.1", "login:ipfail:10.9.6.1"}) {
            assertEquals("2", redis.opsForValue().get(key));
            Long ttl = redis.getExpire(key);
            org.junit.jupiter.api.Assertions.assertTrue(ttl != null && ttl > 0 && ttl <= 60, key + " ttl=" + ttl);
        }
        Long userTtl = redis.getExpire("login:ufail:" + USER);
        org.junit.jupiter.api.Assertions.assertTrue(userTtl != null && userTtl > 60 && userTtl <= 600, "ttl=" + userTtl);
    }
}
