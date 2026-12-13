package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 角色变更撤权（真实 Spring/PG/HTTP）：
 * - 改绑用户角色后目标用户旧会话 401，未受影响用户会话保持；
 * - 角色菜单覆盖变更后，绑该角色的用户旧会话 401；
 * - 删除角色后，绑该角色的用户旧会话 401。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RoleChangeSessionIT extends AccessITBase {

    private static final long USER_A = 9611L;
    private static final long USER_B = 9612L;
    private static final long USER_C = 9614L;
    private static final long ROLE_A = 9611L;
    private static final long ROLE_B = 9612L;
    private static final long ROLE_C = 9613L;
    private static final String PASS = "pass123";

    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        String hash = new BCryptPasswordEncoder().encode(PASS);
        for (long[] u : new long[][]{{USER_A, ROLE_A}, {USER_B, ROLE_B}, {USER_C, ROLE_C}}) {
            jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                    + "VALUES (?,1,? ,?,'角色测试用户',1,0)", u[0], "role_it_" + u[0], hash);
            jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                    + "VALUES (?,1,?,'角色测试' || ?,'TENANT',0)", u[1], "ROLE_IT_" + u[1], u[1]);
            jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?,?)", u[0], u[1]);
        }
        adminToken = login("admin", "admin123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM sys_role_menu WHERE role_id IN (?,?,?)", ROLE_A, ROLE_B, ROLE_C);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id IN (?,?,?) OR role_id IN (?,?,?)",
                USER_A, USER_B, USER_C, ROLE_A, ROLE_B, ROLE_C);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id IN (?,?,?)", ROLE_A, ROLE_B, ROLE_C);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id IN (?,?,?)", USER_A, USER_B, USER_C);
    }

    @Test
    @DisplayName("改绑角色/改角色菜单/删角色均在提交后注销受影响用户，未受影响用户保持会话")
    void roleMutationsRevokeAffectedUsersOnly() {
        String tokenA = login("role_it_" + USER_A, PASS);
        String tokenB = login("role_it_" + USER_B, PASS);
        String tokenC = login("role_it_" + USER_C, PASS);
        assertEquals(0, code(get("/api/auth/me", tokenA)));

        // 1) 改绑角色：A 的 token 失效，B/C 不受影响
        assertEquals(0, code(put("/api/org/users/" + USER_A,
                Map.of("roleIds", List.of(ROLE_A, ROLE_C)), adminToken)));
        assertEquals(401, code(get("/api/auth/me", tokenA)), "角色变更后旧 token 必须失效");
        assertEquals(0, code(get("/api/auth/me", tokenB)));
        assertEquals(0, code(get("/api/auth/me", tokenC)));

        // 2) 角色菜单覆盖变更：绑该角色的 B 失效，C 不受影响
        assertEquals(0, code(post("/api/org/roles/" + ROLE_B + "/menus",
                Map.of("menuIds", List.of()), adminToken)));
        assertEquals(401, code(get("/api/auth/me", tokenB)), "角色菜单变更后绑该角色用户旧 token 必须失效");
        assertEquals(0, code(get("/api/auth/me", tokenC)));

        // 3) 删除角色：刚改绑到 ROLE_C 的 A 失效，C 仍在 ROLE_C 上也失效
        String tokenA2 = login("role_it_" + USER_A, PASS);
        assertEquals(0, code(get("/api/auth/me", tokenA2)));
        assertEquals(0, code(restTemplate.exchange("/api/org/roles/" + ROLE_C,
                org.springframework.http.HttpMethod.DELETE,
                new org.springframework.http.HttpEntity<Void>(bearer(adminToken)), Map.class)));
        assertEquals(401, code(get("/api/auth/me", tokenA2)), "删角色后绑该角色用户旧 token 必须失效");
        assertEquals(401, code(get("/api/auth/me", tokenC)), "另一绑该角色用户同样失效");
    }
}
