package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.realtime.RealtimePushService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SSE 撤权收敛（真实 HTTP 流 + 隔离 Redis DB 15）：
 * - 本实例撤站提交后既有 SSE 立即关闭，关闭后不再收到业务帧；
 * - 原事件名/payload 不变（alert.fired + data.message）；
 * - 模拟其他实例注销共享会话（直接删除 Redis 中的 token 映射，本地不触发监听器）：
 *   下一业务帧发送前被身份校验拒绝并关流。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SseRevocationIT extends AccessITBase {

    private static final long USER_ID = 9641L;
    private static final long ROLE_ID = 9641L;
    private static final long SITE_ID = 9642L;
    private static final String PASS = "pass123";

    @Autowired
    private RealtimePushService pushService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void setUp() {
        clean();
        String hash = new BCryptPasswordEncoder().encode(PASS);
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                + "VALUES (?,1,'sse_it_user',?,'SSE撤权用户',1,0)", USER_ID, hash);
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                + "VALUES (?,1,'SSE_IT','SSE撤权角色','TENANT',0)", ROLE_ID);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?,?)", USER_ID, ROLE_ID);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,1,'SSE撤权站点','factory',1,0)", SITE_ID);
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (?,?)", USER_ID, SITE_ID);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);
    }

    @Test
    @DisplayName("本实例撤站提交后关流且不再收帧；他实例注销后下一帧前被拒")
    void sseStopsAfterRevocationAndRemoteLogout() throws Exception {
        String adminToken = login("admin", "admin123");
        String token = login("sse_it_user", PASS);

        try (SseProbe probe = new SseProbe().open(token)) {
            assertTrue(waitUntil(() -> probe.hasLine("event:connected"), 5_000), "应先收到 connected");
            pushService.alertFired(1L, SITE_ID, 1L, 9L, 9101L, "info", "m", 1, "撤权前可见帧");
            assertTrue(waitUntil(() -> frameReceived(probe.lines(), "alert.fired", "撤权前可见帧"), 5_000),
                    "事件名与 payload 保持原样: " + probe.lines());

            // 撤站（提交后 afterCommit 注销该用户全部会话 → 监听器关流）
            ResponseEntity<Map> bind = post("/api/users/" + USER_ID + "/sites",
                    Map.of("siteIds", List.of()), adminToken);
            assertEquals(0, code(bind));
            assertTrue(waitUntil(probe::closed, 3_000), "撤站提交后既有 SSE 必须关闭");

            // 关流后业务帧不再送达（即使事件仍按租户匹配）
            pushService.alertFired(1L, SITE_ID, 1L, 9L, 9102L, "info", "m", 2, "撤权后不应送达");
            Thread.sleep(500);
            assertFalse(frameReceived(probe.lines(), "alert.fired", "撤权后不应送达"));
        }

        // 模拟多实例：新会话 + 直接删除共享 Redis 的 token 映射（本地监听器不会触发）
        String remoteToken = login("sse_it_user", PASS);
        try (SseProbe probe = new SseProbe().open(remoteToken)) {
            assertTrue(waitUntil(() -> probe.hasLine("event:connected"), 5_000));
            String tokenKey = cn.dev33.satoken.stp.StpUtil.getStpLogic().splicingKeyTokenValue(remoteToken);
            stringRedisTemplate.delete(tokenKey);

            pushService.alertFired(1L, SITE_ID, 1L, 9L, 9103L, "info", "m", 3, "远端注销后不应送达");
            assertTrue(waitUntil(probe::closed, 5_000),
                    "共享会话失效后下一业务帧前应关流, lines=" + probe.lines());
            assertFalse(frameReceived(probe.lines(), "alert.fired", "远端注销后不应送达"));
        }
    }

    /** 判断某事件帧（event 行与其后的 data 行相邻出现）。 */
    private boolean frameReceived(List<String> lines, String event, String dataFragment) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("event:" + event)
                    && i + 1 < lines.size()
                    && lines.get(i + 1).startsWith("data:")
                    && lines.get(i + 1).contains(dataFragment)) {
                return true;
            }
        }
        return false;
    }
}
