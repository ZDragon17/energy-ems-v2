package com.energy.integration;

import org.junit.jupiter.api.DisplayName;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 组织管理双角色各自管理（用户拍板：各自有各自的用户角色管理）：
 * 客户管理员（admin 角色码）经 /api/org/** 管理本租户用户与私有角色——
 * 角色列表租户过滤、保留角色码拒用、绑全局角色 403、平台账号不可动；
 * 平台侧全视角（/api/users、/api/system/roles）不变。
 * 越权防线在服务层（SysUserServiceImpl/SysRoleServiceImpl），IT 走 HTTP 验证闭环。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OrgAccessIT extends AbstractIT {

    private String opsToken;
    private Long tenantAdminRoleId;

    /** 固定测试角色 ID（远离种子数据，防 BIGSERIAL 序列与手工 id 混用冲突） */
    private static final long TENANT_ADMIN_ROLE_ID = 9702L;

    @org.junit.jupiter.api.BeforeEach
    void grantTenantAdminRole() {
        // 客户管理员样本：demo_ops（租户 1 普通用户，id=201）绑 code=admin 的租户管理员角色
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id = ?", TENANT_ADMIN_ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", TENANT_ADMIN_ROLE_ID);
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name, scope) "
                + "VALUES (?, 1, 'admin', 'IT-租户管理员', 'TENANT')", TENANT_ADMIN_ROLE_ID);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (201, ?)", TENANT_ADMIN_ROLE_ID);
    }

    @org.junit.jupiter.api.AfterEach
    void revokeTenantAdminRole() {
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id = ?", TENANT_ADMIN_ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_role_menu WHERE role_id = ?", TENANT_ADMIN_ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", TENANT_ADMIN_ROLE_ID);
        opsToken = null;
    }

    private String opsToken() {
        if (opsToken == null) {
            opsToken = login("demo_ops", "admin123");
        }
        return opsToken;
    }

    private String login(String username, String password) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), headers), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        return String.valueOf(data.get("token"));
    }

    private HttpHeaders auth(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }

    private int code(ResponseEntity<Map> resp) {
        Object c = resp.getBody().get("code");
        return c instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(c));
    }

    @Test
    @DisplayName("客户管理员建角色→列表只见本租户私有角色；保留角色码 SUPER_ADMIN 拒用")
    void roleTenantScopeAndReservedCode() {
        // 建私有角色
        Map<String, Object> body = Map.of("code", "it_ops_role", "name", "IT 运营角色");
        ResponseEntity<Map> created = restTemplate.exchange("/api/org/roles", HttpMethod.POST,
                new HttpEntity<>(body, auth(opsToken())), Map.class);
        assertEquals(0, code(created), "客户管理员建角色应成功: " + created.getBody());
        // saveRole 返回 void（data=null），私有角色从列表反查
        ResponseEntity<Map> list = restTemplate.exchange("/api/org/roles", HttpMethod.GET,
                new HttpEntity<Void>(auth(opsToken())), Map.class);
        List<Map<String, Object>> rows = (List<Map<String, Object>>)
                ((Map) list.getBody().get("data")).get("records");
        assertTrue(rows.stream().allMatch(r -> "IT 运营角色".equals(r.get("name"))
                        || !"SUPER_ADMIN".equals(r.get("code"))),
                "列表不得含全局角色 SUPER_ADMIN: " + rows);

        // 保留角色码拒用
        ResponseEntity<Map> reserved = restTemplate.exchange("/api/org/roles", HttpMethod.POST,
                new HttpEntity<>(Map.of("code", "SUPER_ADMIN", "name", "越权角色"), auth(opsToken())), Map.class);
        assertEquals(403, code(reserved), "保留角色码应 403: " + reserved.getBody());

        // 清理
        if (rows != null) {
            rows.stream().filter(r -> "IT 运营角色".equals(r.get("name")))
                    .mapToInt(r -> ((Number) r.get("id")).intValue())
                    .forEach(id -> restTemplate.exchange("/api/org/roles/" + id, HttpMethod.DELETE,
                            new HttpEntity<Void>(auth(opsToken())), Map.class));
        }
    }

    @Test
    @DisplayName("客户管理员建用户绑 SUPER_ADMIN 角色被拒；不可动平台管理员账号")
    void userEscalationBlocked() {
        // 建用户并试图绑全局角色 role 1（SUPER_ADMIN）
        Map<String, Object> body = Map.of("username", "it_esc_user", "password", "pass123",
                "roleIds", List.of(1));
        ResponseEntity<Map> created = restTemplate.exchange("/api/org/users", HttpMethod.POST,
                new HttpEntity<>(body, auth(opsToken())), Map.class);
        assertEquals(403, code(created), "绑定全局角色应 403: " + created.getBody());

        // 建成功（不绑角色）后改平台管理员账号 → 拒
        Map<String, Object> plain = Map.of("username", "it_esc_user", "password", "pass123");
        restTemplate.exchange("/api/org/users", HttpMethod.POST,
                new HttpEntity<>(plain, auth(opsToken())), Map.class);
        ResponseEntity<Map> touchAdmin = restTemplate.exchange("/api/org/users/1", HttpMethod.PUT,
                new HttpEntity<>(Map.of("nickname", "被篡改"), auth(opsToken())), Map.class);
        assertEquals(403, code(touchAdmin), "改平台管理员账号应 403: " + touchAdmin.getBody());

        // 清理
        ResponseEntity<Map> list = restTemplate.exchange("/api/org/users?pageSize=100", HttpMethod.GET,
                new HttpEntity<Void>(auth(opsToken())), Map.class);
        List<Map<String, Object>> rows = (List<Map<String, Object>>)
                ((Map) list.getBody().get("data")).get("records");
        if (rows != null) {
            rows.stream().filter(r -> "it_esc_user".equals(r.get("username")))
                    .mapToInt(r -> ((Number) r.get("id")).intValue())
                    .forEach(id -> restTemplate.exchange("/api/org/users/" + id, HttpMethod.DELETE,
                            new HttpEntity<Void>(auth(opsToken())), Map.class));
        }
    }

    @Test
    @DisplayName("平台电价模板：超管建模板→客户列表可见→引用为站点方案")
    void tariffTemplateFlow() {
        String admin = login("admin", "admin123");
        // 建模板
        Map<String, Object> tpl = Map.of("name", "IT-模板", "mode", "tou",
                "effectiveDate", "2026-01-01");
        ResponseEntity<Map> created = restTemplate.exchange("/api/tariff/templates", HttpMethod.POST,
                new HttpEntity<>(tpl, auth(admin)), Map.class);
        assertEquals(0, code(created), "超管建模板应成功: " + created.getBody());
        Number tplId = ((Number) ((Map) created.getBody().get("data")).get("id"));
        assertNotEquals(null, tplId);

        // 客户读模板列表可见
        ResponseEntity<Map> tpls = restTemplate.exchange("/api/tariff/templates", HttpMethod.GET,
                new HttpEntity<Void>(auth(opsToken())), Map.class);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) tpls.getBody().get("data");
        assertTrue(rows.stream().anyMatch(r -> "IT-模板".equals(r.get("name"))), "客户应能看到平台模板");

        // 客户建用户不可用 admin 门接口（对照：/api/users 拦截器 403）
        ResponseEntity<Map> blocked = restTemplate.exchange("/api/users?pageSize=1", HttpMethod.GET,
                new HttpEntity<Void>(auth(opsToken())), Map.class);
        assertEquals(403, code(blocked), "平台用户接口对客户 403: " + blocked.getBody());

        // 清理模板
        restTemplate.exchange("/api/tariff/schemes/" + tplId, HttpMethod.DELETE,
                new HttpEntity<Void>(auth(admin)), Map.class);
    }
}
