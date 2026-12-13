package com.energy.system.service;

import com.energy.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 登录失败限流器：三层计数，既防撞库/爆破，又避免「故意输错把真用户锁死」。
 *
 * <ol>
 *   <li><b>用户名+IP</b>（{@code login:fail:{u}:{ip}}）：60 秒内失败 5 次，该 IP 对该账号被拒。
 *       攻击者从别的 IP 试错只会锁住他自己的 IP，真用户从常用 IP 登录不受影响。</li>
 *   <li><b>单 IP 跨用户名</b>（{@code login:ipfail:{ip}}）：60 秒内失败 20 次，该 IP 全部登录被拒，
 *       挡住一个 IP 对大量账号喷密码，也堵住「同 IP 换用户名」绕开第 1 层。</li>
 *   <li><b>用户名全局</b>（{@code login:ufail:{u}}）：10 分钟内失败 30 次视为该账号正遭分布式爆破，
 *       进入降级——只放行「成功登录过的常用 IP」（{@code login:known:{u}:{ip}}，30 天），陌生 IP 被拒。
 *       不硬锁账号（否则攻击者重新获得锁人能力）；也不做 sleep 延迟（会让匿名接口被拖垮 Tomcat 线程）。
 *       代价：被爆破期间真用户从新 IP 登录要等窗口过去。</li>
 * </ol>
 *
 * <p>窗口均从首次失败起算、窗口内不续期；登录成功清零该「用户名+IP」计数并登记常用 IP。
 * fail-open：Redis 故障时放行登录并记 warn（可用性优先），限流为尽力而为。</p>
 */
@Slf4j
@Component
public class LoginRateLimiter {

    private static final String USER_IP_PREFIX = "login:fail:";
    private static final String IP_PREFIX = "login:ipfail:";
    private static final String USER_PREFIX = "login:ufail:";
    private static final String KNOWN_PREFIX = "login:known:";

    /** 第 1 层：同账号同 IP 窗口内最大失败次数，第 6 次尝试被拒 */
    private static final int MAX_USER_IP_FAILS = 5;
    /** 第 2 层：同 IP 跨账号窗口内最大失败次数 */
    private static final int MAX_IP_FAILS = 20;
    /** 第 3 层：同账号全局（不分 IP）窗口内最大失败次数，达到后仅放行常用 IP */
    private static final int MAX_USER_GLOBAL_FAILS = 30;

    private static final Duration SHORT_WINDOW = Duration.ofSeconds(60);
    private static final Duration USER_GLOBAL_WINDOW = Duration.ofMinutes(10);
    private static final Duration KNOWN_IP_TTL = Duration.ofDays(30);

    private static final String BLOCKED_MSG = "尝试过于频繁，请稍后再试";
    private static final String DEGRADED_MSG = "该账号近期登录失败过多，暂仅允许常用地址登录，请稍后再试";

    private static final RedisScript<Long> INCR_WITH_WINDOW = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) "
                    + "if c == 1 then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1])) end "
                    + "return c", Long.class);

    private final StringRedisTemplate redisTemplate;

    /**
     * 构造注入。
     *
     * @param redisTemplate Redis 模板（复用项目既有 StringRedisTemplate bean）
     */
    public LoginRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 登录前置检查：任一层达阈值则拒绝本次登录。
     *
     * @param username 登录名
     * @param ip       客户端 IP
     * @throws BusinessException 尝试过于频繁时抛出（429）
     */
    public void checkBlocked(String username, String ip) {
        if (isBlank(username)) {
            return;
        }
        String u = safe(username);
        String addr = safe(ip);
        if (atLeast(IP_PREFIX + addr, MAX_IP_FAILS) || atLeast(USER_IP_PREFIX + u + ":" + addr, MAX_USER_IP_FAILS)) {
            throw new BusinessException(429, BLOCKED_MSG);
        }
        if (atLeast(USER_PREFIX + u, MAX_USER_GLOBAL_FAILS) && !isKnownIp(u, addr)) {
            throw new BusinessException(429, DEGRADED_MSG);
        }
    }

    /**
     * 记录一次登录失败（三层计数各加一）。
     *
     * @param username 登录名
     * @param ip       客户端 IP
     */
    public void recordFailure(String username, String ip) {
        if (isBlank(username)) {
            return;
        }
        String u = safe(username);
        String addr = safe(ip);
        incrWithWindow(USER_IP_PREFIX + u + ":" + addr, SHORT_WINDOW);
        incrWithWindow(IP_PREFIX + addr, SHORT_WINDOW);
        incrWithWindow(USER_PREFIX + u, USER_GLOBAL_WINDOW);
    }

    /**
     * 登录成功：清零「用户名+IP」失败计数，并把该 IP 登记为该账号的常用 IP。
     * 同 IP 跨账号与账号全局计数不清（成功一次不代表攻击结束），自然过期。
     *
     * @param username 登录名
     * @param ip       客户端 IP
     */
    public void recordSuccess(String username, String ip) {
        if (isBlank(username)) {
            return;
        }
        String u = safe(username);
        String addr = safe(ip);
        try {
            redisTemplate.delete(USER_IP_PREFIX + u + ":" + addr);
            redisTemplate.opsForValue().set(KNOWN_PREFIX + u + ":" + addr, "1", KNOWN_IP_TTL);
        } catch (Exception e) {
            log.warn("登录限流成功登记失败（Redis 不可用？）username={}", u, e);
        }
    }

    private boolean atLeast(String key, int threshold) {
        try {
            String count = redisTemplate.opsForValue().get(key);
            return count != null && Long.parseLong(count) >= threshold;
        } catch (Exception e) {
            log.warn("登录限流查询失败（Redis 不可用？）key={}", key, e);
            return false;
        }
    }

    private boolean isKnownIp(String u, String addr) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(KNOWN_PREFIX + u + ":" + addr));
        } catch (Exception e) {
            log.warn("登录限流常用 IP 查询失败（Redis 不可用？）username={}", u, e);
            return true;
        }
    }

    /** INCR 与首次 EXPIRE 在 Redis 内原子执行：不存在「已自增、未设过期」的中间态，进程或连接中断也不会留下永不过期的计数 key。 */
    private void incrWithWindow(String key, Duration window) {
        try {
            redisTemplate.execute(INCR_WITH_WINDOW, List.of(key), String.valueOf(window.toSeconds()));
        } catch (Exception e) {
            log.warn("登录限流计数失败（Redis 不可用？）key={}", key, e);
        }
    }

    /** 截断到 64 字符：/api/auth/login 匿名可达，任意长输入会制造超大 Redis key（无认证内存滥用面）。 */
    private static String safe(String s) {
        if (s == null || s.isBlank()) {
            return "unknown";
        }
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    private boolean isBlank(String username) {
        return username == null || username.isBlank();
    }
}
