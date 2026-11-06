package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用户可见菜单集成测试（角色菜单 ∩ 租户模块 打通验收）：
 * 1) 未分配角色 → 继承租户模块全量（兼容规则）；2) 分配子集 → 交集裁剪；
 * 3) 租户未开通模块 → 即使菜单已分配也不可见。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class UserMenuIT extends AbstractIT {

    private static final long USER_ID = 9401L;
    private static final long ROLE_ID = 9401L;

    @BeforeEach
    void setUp() {
        clean();
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?, 1, 'menu_it_user', ?, '菜单测试用户', 1, 0)",
                USER_ID, encoded);
        jdbcTemplate.update(
                "INSERT INTO sys_role (id, tenant_id, code, name, remark) VALUES (?, 1, 'MENU_IT', '菜单测试角色', 'IT')",
                ROLE_ID);
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", USER_ID, ROLE_ID);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM sys_role_menu WHERE role_id = ?", ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        // 恢复测试期间可能关闭的租户模块
        jdbcTemplate.update("UPDATE tenant_module SET enabled = 1 WHERE tenant_id = 1");
    }

    @Test
    void unassignedRoleInheritsTenantModules() {
        String token = login("menu_it_user", "pass123");
        List<String> paths = myMenus(token);
        // V20 种子覆盖 5 个模块的 C 菜单；演示租户模块全开 → 应含各模块代表页。
        // 双角色后台分离：继承的是"业务侧"全量——平台管理面（/admin、/system、/platform）不下发
        assertTrue(paths.contains("/dashboard"), "未分配应继承含 /dashboard");
        assertTrue(paths.contains("/vpp/settlement"), "未分配应继承含 /vpp/settlement");
        assertTrue(paths.contains("/alert/center"), "未分配应继承含 /alert/center");
        assertTrue(paths.contains("/asset/sites"), "资产自助（站点/设备）下发给客户（自有资产自助维护）");
        assertTrue(paths.contains("/alert/rules"), "告警规则随告警中心下发给客户");
        assertTrue(paths.stream().noneMatch(p -> p.startsWith("/admin/") || p.startsWith("/system/") || p.equals("/platform")),
                "平台管理面不下发给客户用户: " + paths);
    }

    @Test
    void assignedSubsetIntersects() {
        // 只分配 收益报表(23) 与 光储充概览(31)
        jdbcTemplate.update(
                "INSERT INTO sys_role_menu (role_id, menu_id) VALUES (?, 23), (?, 31)", ROLE_ID, ROLE_ID);
        String token = login("menu_it_user", "pass123");
        List<String> paths = myMenus(token);
        assertEquals(2, paths.size(), "应只含分配的两个菜单页");
        assertTrue(paths.contains("/revenue/report"));
        assertTrue(paths.contains("/evcs/dashboard"));
    }

    @Test
    void disabledTenantModuleWins() {
        // 分配了收益报表，但租户未开通 revenue 模块 → 不可见
        jdbcTemplate.update("INSERT INTO sys_role_menu (role_id, menu_id) VALUES (?, 23)", ROLE_ID);
        jdbcTemplate.update(
                "UPDATE tenant_module SET enabled = 0 WHERE tenant_id = 1 AND module_code = 'revenue'");
        String token = login("menu_it_user", "pass123");
        List<String> paths = myMenus(token);
        assertTrue(!paths.contains("/revenue/report"), "租户模块关闭应裁掉已分配菜单");
    }

    @SuppressWarnings("unchecked")
    private List<String> myMenus(String token) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/system/users/me/menus", HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertEquals(0, resp.getBody().get("code"), "接口应成功");
        return (List<String>) resp.getBody().get("data");
    }

    private String login(String username, String password) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", h),
                Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "登录失败");
        return (String) data.get("token");
    }
}
