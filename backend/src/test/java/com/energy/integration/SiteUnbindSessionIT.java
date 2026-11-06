package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 撤站（含清空）后失效目标用户全部会话（真实 Spring/PG/HTTP，Redis 隔离 DB 15）：
 * - 解绑提交后旧 token 立即 401，重登后按新集合被拒；
 * - 事务回滚（重复站点触发唯一键冲突）不注销用户、绑定保持原样；
 * - 租户管理员跨租户绑站点被拒且不影响目标用户会话。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteUnbindSessionIT extends AccessITBase {

    private static final long USER_ID = 9601L;
    private static final long ROLE_ID = 9601L;
    private static final long SITE_A = 9602L;
    private static final long SITE_B = 9603L;
    private static final long FOREIGN_TENANT = 9604L;
    private static final long FOREIGN_SITE = 9605L;
    private static final long OPS_ADMIN_ROLE = 9606L;
    private static final String PASS = "pass123";

    @BeforeEach
    void setUp() {
        clean();
        String hash = new BCryptPasswordEncoder().encode(PASS);
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                + "VALUES (?,1,'unbind_it_user',?,'撤站测试用户',1,0)", USER_ID, hash);
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                + "VALUES (?,1,'UNBIND_IT','撤站测试角色','TENANT',0)", ROLE_ID);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?,?)", USER_ID, ROLE_ID);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,1,'撤站A','factory',1,0)", SITE_A);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,1,'撤站B','factory',1,0)", SITE_B);
        jdbcTemplate.update("INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?,'他租户',1,0)", FOREIGN_TENANT);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,?,'他租户站点','factory',1,0)", FOREIGN_SITE, FOREIGN_TENANT);
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (?,?)", USER_ID, SITE_A);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM user_site WHERE site_id = ?", FOREIGN_SITE);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ? OR role_id IN (?,?)",
                USER_ID, ROLE_ID, OPS_ADMIN_ROLE);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id IN (?,?)", ROLE_ID, OPS_ADMIN_ROLE);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?,?,?)", SITE_A, SITE_B, FOREIGN_SITE);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", FOREIGN_TENANT);
    }

    @Test
    @DisplayName("解绑清空后旧 token 401，重登按新集合被拒；回滚不误踢")
    void unbindRevokesSessionAfterCommitAndRollbackDoesNot() {
        String token = login("unbind_it_user", PASS);
        assertEquals(0, code(get("/api/devices?siteId=" + SITE_A, token)), "绑定站点 A 应可见");

        String adminToken = login("admin", "admin123");
        // 1) 清空绑定：提交后旧会话立即失效
        assertEquals(0, code(post("/api/users/" + USER_ID + "/sites", Map.of("siteIds", List.of()), adminToken)));
        assertEquals(401, code(get("/api/auth/me", token)), "撤站提交后旧 token 必须失效");

        // 2) 重新登录：新集合为空，直接按站点访问被拒
        String fresh = login("unbind_it_user", PASS);
        assertEquals(403, code(get("/api/devices?siteId=" + SITE_A, fresh)),
                "新会话可见集合为空，站点 A 应 403（不再按旧快照放行）");

        // 3) 事务回滚：重复站点触发唯一键冲突，绑定与会话保持原样（不得误踢）
        ResponseEntity<Map> rollback = post("/api/users/" + USER_ID + "/sites",
                Map.of("siteIds", List.of(SITE_A, SITE_A)), adminToken);
        assertNotEquals(0, code(rollback), "重复站点应失败并回滚: " + rollback.getBody());
        assertEquals(0, code(get("/api/auth/me", fresh)), "回滚的撤站事务不得注销用户");
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_site WHERE user_id = ?", Long.class, USER_ID),
                "回滚后绑定保持清空原样");

        // 4) 租户管理员跨租户绑站点被拒（ensureScoped 早返回），目标会话不受影响
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                + "VALUES (?,1,'admin','IT-租户管理员','TENANT',0)", OPS_ADMIN_ROLE);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (201, ?)", OPS_ADMIN_ROLE);
        String opsToken = login("demo_ops", "admin123");
        ResponseEntity<Map> foreign = post("/api/users/" + USER_ID + "/sites",
                Map.of("siteIds", List.of(FOREIGN_SITE)), opsToken);
        assertEquals(403, code(foreign), "跨租户站点应 403: " + foreign.getBody());
        assertEquals(0, code(get("/api/auth/me", fresh)), "被拒绝的绑定请求不得影响目标用户会话");
    }
}
