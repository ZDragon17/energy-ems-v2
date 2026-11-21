package com.energy.integration;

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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 租户停用进入访问控制链（真实 Spring/PG/HTTP + 隔离 Redis DB 15）：
 * 停用提交后旧 token 被拒、新登录被拒、SSE 关闭；平台超管会话不受影响；
 * 平台自有租户不可通过普通入口停用；重新启用后可再登录。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TenantDisableIT extends AccessITBase {

    private static final long TENANT_ID = 9621L;
    private static final long USER_ID = 9621L;
    private static final String PASS = "pass123";

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private com.energy.system.service.TenantAccessService tenantAccessService;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update("INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?,'停用测试租户',1,0)", TENANT_ID);
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                + "VALUES (?,?,?,?,'停用测试用户',1,0)",
                USER_ID, TENANT_ID, "disable_it_user", new BCryptPasswordEncoder().encode(PASS));
    }

    @AfterEach
    void clean() {
        if (stringRedisTemplate != null) {
            java.util.Set<String> keys = stringRedisTemplate.keys("*");
            if (keys != null) {
                stringRedisTemplate.delete(keys);
            }
        }
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", TENANT_ID);
    }

    @Test
    @DisplayName("停用：旧 token/新登录/SSE 全拒，平台超管不受影响；状态门拦截残留会话；恢复后新登录可用")
    void disabledTenantBlocksOldAndNewAccessAndClosesStreams() throws Exception {
        String platformToken = login("admin", "admin123");
        String tenantToken = login("disable_it_user", PASS);
        assertEquals(0, code(get("/api/auth/me", tenantToken)), "停用前用户可用");
 
        try (SseProbe probe = new SseProbe().open(tenantToken)) {
            assertTrue(waitUntil(() -> probe.hasLine("event:connected"), 5_000), "应先收到 connected");
 
            assertEquals(0, code(put("/api/tenants/" + TENANT_ID, Map.of("status", 0), platformToken)),
                    "停用提交应成功");
 
            assertTrue(waitUntil(probe::closed, 5_000), "停用提交后既有 SSE 必须关闭, lines=" + probe.lines());
        }
 
        assertEquals(401, code(get("/api/auth/me", tenantToken)), "停用提交后租户用户旧 token 已被注销");
        ResponseEntity<Map> relogin = restTemplate.exchange("/api/auth/login",
                org.springframework.http.HttpMethod.POST,
                new org.springframework.http.HttpEntity<>(Map.of("username", "disable_it_user", "password", PASS),
                        jsonHeaders()), Map.class);
        assertEquals(403, code(relogin), "停用租户新登录应被拒: " + relogin.getBody());
 
        // 平台超管管理别的停用租户，自身会话不得被踢
        assertEquals(0, code(get("/api/auth/me", platformToken)), "平台超管会话不受他租户停用影响");
 
        // 平台自有租户（tenant 1）不可通过普通停用入口停用
        assertEquals(403, code(put("/api/tenants/1", Map.of("status", 0), platformToken)));
 
        // 多实例语义：停用已在其他实例提交、本实例缓存已过期时，每请求状态门拒绝残留会话
        assertEquals(0, code(put("/api/tenants/" + TENANT_ID, Map.of("status", 1), platformToken)));
        String lagToken = login("disable_it_user", PASS);
        jdbcTemplate.update("UPDATE sys_tenant SET status = 0 WHERE id = ?", TENANT_ID);
        tenantAccessService.invalidate(TENANT_ID);
        assertEquals(403, code(get("/api/auth/me", lagToken)), "状态门必须拒绝停用租户的残留会话");
        assertEquals(0, code(post("/api/auth/logout", Map.of(), lagToken)), "停用后仍允许主动退出");
 
        // 重新启用：仅恢复登录资格，不恢复旧 token
        jdbcTemplate.update("UPDATE sys_tenant SET status = 1 WHERE id = ?", TENANT_ID);
        tenantAccessService.invalidate(TENANT_ID);
        assertEquals(401, code(get("/api/auth/me", tenantToken)), "已注销 token 不会因启用而复活");
        String fresh = login("disable_it_user", PASS);
        assertEquals(0, code(get("/api/auth/me", fresh)), "重新启用后可新登录");
    }

    private org.springframework.http.HttpHeaders jsonHeaders() {
        org.springframework.http.HttpHeaders h = new org.springframework.http.HttpHeaders();
        h.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return h;
    }
}
