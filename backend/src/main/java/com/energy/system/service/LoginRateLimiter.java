package com.energy.system.service;

import com.energy.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 登录失败限流器：按用户名在固定窗口内统计失败次数，超阈值临时封禁，防撞库/暴力破解。
 *
 * <p>计数存 Redis（key = login:fail:{username}），窗口从首次失败起算 60 秒，
 * 窗口内后续失败只累加、不续期；登录成功立即清零。只挡高频试错，
 * 不影响正常用户偶尔输错（阈值 5 次内均可继续尝试）。</p>
 *
 * <p>fail-open 设计：Redis 故障时放行登录并记 warn（可用性优先），限流为尽力而为。</p>
 */
@Slf4j
@Component
public class LoginRateLimiter {

    /** 失败计数 key 前缀 */
    private static final String KEY_PREFIX = "login:fail:";

    /** 窗口内允许的最大失败次数：第 6 次登录尝试被拒 */
    private static final int MAX_FAILS = 5;

    /** 计数窗口：从首次失败起 60 秒 */
    private static final Duration WINDOW = Duration.ofSeconds(60);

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
     * 登录前置检查：窗口内失败次数达阈值则拒绝本次登录。
     *
     * @param username 登录名
     * @throws BusinessException 尝试过于频繁时抛出
     */
    public void checkBlocked(String username) {
        if (isBlank(username)) {
            return;
        }
        Long fails = getFailCount(username);
        if (fails != null && fails >= MAX_FAILS) {
            throw new BusinessException(429, "尝试过于频繁，请稍后再试");
        }
    }

    /**
     * 记录一次登录失败：首次失败设置窗口过期，窗口内后续失败只累加不续期。
     *
     * @param username 登录名
     */
    public void recordFailure(String username) {
        if (isBlank(username)) {
            return;
        }
        try {
            // 截断到 64 字符：/api/auth/login 匿名可达，任意长 username 会制造
            // 超大 Redis key（60s TTL 内仍是无认证内存滥用面）
            String safe = username.length() > 64 ? username.substring(0, 64) : username;
            String key = KEY_PREFIX + safe;
            // INCR 原子自增，并发登录同账号也不会丢计数
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null && count == 1L) {
                try {
                    redisTemplate.expire(key, WINDOW);
                } catch (Exception expireEx) {
                    // 补偿（P2）：INCR 成功而 EXPIRE 丢失 = key 永不过期，后续登录被永久
                    // 拒绝且 reset 只在登录成功后触发 → 死锁。删除计数重来（与
                    // TelemetryService expire 失败删 key 补偿同口径）
                    redisTemplate.delete(key);
                    throw expireEx;
                }
            }
        } catch (Exception e) {
            // fail-open：Redis 故障不阻断登录（可用性优先），限流为尽力而为
            log.warn("登录限流计数失败（Redis 不可用？）username={}", username, e);
        }
    }

    /**
     * 登录成功后清零失败计数。
     *
     * @param username 登录名
     */
    public void reset(String username) {
        if (isBlank(username)) {
            return;
        }
        try {
            redisTemplate.delete(KEY_PREFIX + username);
        } catch (Exception e) {
            log.warn("登录限流清零失败（Redis 不可用？）username={}", username, e);
        }
    }

    /**
     * 读失败计数，Redis 故障返回 null（fail-open 放行，不阻断登录）。
     */
    private Long getFailCount(String username) {
        try {
            String count = redisTemplate.opsForValue().get(KEY_PREFIX + username);
            return count == null ? null : Long.parseLong(count);
        } catch (Exception e) {
            log.warn("登录限流查询失败（Redis 不可用？）username={}", username, e);
            return null;
        }
    }

    private boolean isBlank(String username) {
        return username == null || username.isBlank();
    }
}
