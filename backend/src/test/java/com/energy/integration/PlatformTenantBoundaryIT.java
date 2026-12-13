package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台/租户定界契约（2026-11-12 定界五案 + R64/R65 走查规则的固化回归）：
 *
 * <p>每条用例对应一条已确立的边界规则，破坏即测试红——防止后续改动静默回退：</p>
 * <ul>
 *   <li>平台用户列表只见平台自身账号（tenant 1），客户账号归客户门户；</li>
 *   <li>平台角色列表只见 PLATFORM 全局角色，租户角色（内置 admin 锚点 + 自建）不下发；</li>
 *   <li>租户视角（org）恒见本租户全部角色，含内置 admin 锚点（只读保护）；</li>
 *   <li>站点名同租户唯一（重名 409），不同租户不冲突；</li>
 *   <li>ModuleCatalog：V64 设计器新路径 + 历史别名 + 设备类型/厂商页均登记到积木。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class PlatformTenantBoundaryIT extends AbstractIT {

    private static final long PLATFORM_USER_ID = 9701L;
    private static final long TENANT_ID = 9702L;
    private static final long TENANT_ROLE_ID = 9702L;
    private static final long TENANT_USER_ID = 9702L;
    private static final long SITE_A = 9702L;
    private static final long SITE_B = 9703L;

    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        // 平台自身租户（tenant 1）的运维账号
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?, 1, 'boundary_platform', ?, '平台账号', 1, 0)",
                PLATFORM_USER_ID, encoded);
        // 客户租户 + 内置 admin 锚点角色 + 客户账号
        jdbcTemplate.update(
                "INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?, '定界测试客户', 1, 0)", TENANT_ID);
        jdbcTemplate.update(
                "INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted) "
                        + "VALUES (?, ?, 'admin', '租户管理员', 'TENANT', 0)", TENANT_ROLE_ID, TENANT_ID);
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?, ?, 'boundary_tenant', ?, '客户账号', 1, 0)",
                TENANT_USER_ID, TENANT_ID, encoded);
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", TENANT_USER_ID, TENANT_ROLE_ID);
        jdbcTemplate.update(
                "INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled) "
                        + "VALUES (?, 'asset', '资产自助', 1), (?, 'admin', '平台管理', 1)",
                TENANT_ID, TENANT_ID);
        // 两个站点：A 属平台演示租户（tenant 1）、B 属客户租户——同名单独成立、跨租户同名也成立
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '定界站点A', 'factory', 1, 0)", SITE_A);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, ?, '定界站点B', 'factory', 1, 0)", SITE_B, TENANT_ID);
        adminToken = login("admin", "admin123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id IN (?, ?)", PLATFORM_USER_ID, TENANT_USER_ID);
        jdbcTemplate.update("DELETE FROM sys_role_menu WHERE role_id = ?", TENANT_ROLE_ID);
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", TENANT_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id IN (?, ?)", PLATFORM_USER_ID, TENANT_USER_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", TENANT_ROLE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", TENANT_ID);
    }

    // ==================== 用户列表范围 ====================

    @Test
    @SuppressWarnings("unchecked")
    void platformUserListDefaultsToPlatformOnly() {
        Map<String, Object> body = get("/api/system/users?pageNum=1&pageSize=100", adminToken);
        List<String> names = usernames(body);
        assertTrue(names.contains("boundary_platform"), "平台自身账号应可见");
        assertFalse(names.contains("boundary_tenant"), "客户账号不应出现在平台默认列表");
    }

    @Test
    @SuppressWarnings("unchecked")
    void platformUserListWithTenantUsersReturnsAll() {
        Map<String, Object> body = get("/api/system/users?pageNum=1&pageSize=100&includeTenantUsers=true", adminToken);
        List<String> names = usernames(body);
        assertTrue(names.contains("boundary_platform"), "平台账号应可见");
        assertTrue(names.contains("boundary_tenant"), "显式包含租户用户时应可见（用户管理选择器口径）");
    }

    // ==================== 角色列表范围 ====================

    @Test
    @SuppressWarnings("unchecked")
    void platformRoleListExcludesTenantAnchors() {
        Map<String, Object> body = get("/api/system/roles?pageNum=1&pageSize=100", adminToken);
        List<Map<String, Object>> roles =
                (List<Map<String, Object>>) ((Map<String, Object>) body.get("data")).get("records");
        assertTrue(roles.stream().noneMatch(r -> "admin".equals(r.get("code")) && r.get("tenantId") != null),
                "租户内置 admin 锚点不应出现在平台角色列表");
        assertTrue(roles.stream().anyMatch(r -> "SUPER_ADMIN".equals(r.get("code"))),
                "平台全局角色应可见");
    }

    @Test
    @SuppressWarnings("unchecked")
    void orgRoleListShowsOwnTenantAnchor() {
        // 客户账号登录 org 视角：应看到本租户的 admin 锚点（只读保护）而不见他租户角色
        String token = login("boundary_tenant", "pass123");
        Map<String, Object> body = get("/api/org/roles?pageNum=1&pageSize=50", token);
        List<Map<String, Object>> roles =
                (List<Map<String, Object>>) ((Map<String, Object>) body.get("data")).get("records");
        assertTrue(roles.stream().allMatch(r -> Long.valueOf(9702L).equals(((Number) r.get("tenantId")).longValue())),
                "租户视角只应见本租户角色");
        assertTrue(roles.stream().anyMatch(r -> "admin".equals(r.get("code"))), "本租户 admin 锚点应可见");
    }

    // ==================== 站点名唯一 ====================

    @Test
    void duplicateSiteNameRejectedWithinTenant() {
        Map<String, Object> body = post("/api/sites",
                "{\"name\":\"定界站点A\",\"type\":\"factory\"}", adminToken);
        assertEquals(409, ((Number) body.get("code")).intValue(), "同租户重名应 409");
    }

    @Test
    void sameNameAllowedAcrossTenants() {
        // 客户租户已持有「定界站点B」（setUp 预置）；平台租户（tenant 1）建同名站点应放行——
        // 名称唯一性是租户内口径，跨租户同名不冲突；创建落在平台自身租户
        Map<String, Object> body = post("/api/sites",
                "{\"name\":\"定界站点B\",\"type\":\"factory\"}", adminToken);
        assertEquals(0, ((Number) body.get("code")).intValue(), "跨租户同名应放行");
        Long newId = body.get("data") == null ? null : ((Number) body.get("data")).longValue();
        assertNotNull(newId, "创建应返回站点 ID");
        Map<String, Object> created = jdbcTemplate.queryForMap(
                "SELECT tenant_id FROM site WHERE id = ?", newId);
        assertEquals(1L, ((Number) created.get("tenant_id")).longValue(), "新站点应归平台自身租户");
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", newId);
    }

    // ==================== ModuleCatalog 登记 ====================

    @Test
    void designerLegacyAndNewPathsResolveToModule() {
        assertResolves("/bigscreen/designer", "bigscreen");
        assertResolves("/admin/dashboard-designer", "bigscreen");
        assertResolves("/admin/device-types", "admin");
        assertResolves("/admin/manufacturers", "admin");
    }

    private void assertResolves(String path, String expectedModule) {
        var module = com.energy.system.service.ModuleCatalog.moduleOf(path);
        assertTrue(module.isPresent(), "路径未登记积木: " + path);
        assertEquals(expectedModule, module.get(), "路径归属积木不符: " + path);
    }

    // ==================== 帮助方法 ====================

    @SuppressWarnings("unchecked")
    private List<String> usernames(Map<String, Object> body) {
        Map<String, Object> page = (Map<String, Object>) body.get("data");
        return ((List<Map<String, Object>>) page.get("records")).stream()
                .map(r -> (String) r.get("username")).toList();
    }

    private Map<String, Object> get(String url, String token) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);
        ResponseEntity<Map> resp = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertNotNull(resp.getBody());
        return resp.getBody();
    }

    private Map<String, Object> post(String url, String json, String token) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(url, HttpMethod.POST, new HttpEntity<>(json, h), Map.class);
        assertNotNull(resp.getBody());
        return resp.getBody();
    }

    private String login(String username, String password) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", h), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "登录失败: " + resp.getBody());
        return (String) data.get("token");
    }
}
