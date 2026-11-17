package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 租户管理员的可见站点是登录时的全租户站点快照：A 新建站点后，同租户已登录的管理员 B
 * 不必重登即可改/删该站点（此前只刷新建站者自己的会话，B 会被 assertSiteVisible 403）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteSnapshotSyncIT extends AccessITBase {

    private static final long ADMIN_ROLE = 9701L;
    private static final long USER_B = 9702L;
    private static final String PASS = "pass123";

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                + "VALUES (?,1,'admin','IT-租户管理员','TENANT',0)", ADMIN_ROLE);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (201, ?)", ADMIN_ROLE);
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?,1,'snap_admin_b',?,'快照同步管理员B',1,0)",
                USER_B, new BCryptPasswordEncoder().encode(PASS));
        // B 与 demo_ops 同权限集（含 admin 角色），仅用户不同
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) "
                + "SELECT ?, role_id FROM sys_user_role WHERE user_id = 201", USER_B);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM site WHERE name LIKE 'SNAP-IT-%'");
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ? OR role_id = ?", USER_B, ADMIN_ROLE);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", ADMIN_ROLE);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_B);
    }

    @Test
    @DisplayName("A 新建站点后，同租户已登录管理员 B 无需重登即可修改该站点")
    void otherTenantAdminSeesNewSiteWithoutRelogin() {
        String tokenA = login("demo_ops", "admin123");
        String tokenB = login("snap_admin_b", PASS);
        assertEquals(0, code(get("/api/sites", tokenB)), "B 登录后应可访问站点列表");

        String name = "SNAP-IT-" + System.nanoTime();
        ResponseEntity<Map> created = post("/api/sites", Map.of("name", name, "type", "factory"), tokenA);
        assertEquals(0, code(created), "A 建站应成功: " + created.getBody());
        Long siteId = jdbcTemplate.queryForObject("SELECT id FROM site WHERE name = ?", Long.class, name);

        ResponseEntity<Map> byA = put("/api/sites/" + siteId, Map.of("name", name, "type", "factory"), tokenA);
        assertEquals(0, code(byA), "建站者自己可改: " + byA.getBody());
        ResponseEntity<Map> byB = put("/api/sites/" + siteId, Map.of("name", name, "type", "factory"), tokenB);
        assertEquals(0, code(byB), "同租户管理员 B 不重登也应可改新站点: " + byB.getBody());
    }
}
