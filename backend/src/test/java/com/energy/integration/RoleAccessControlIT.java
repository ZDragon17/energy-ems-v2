package com.energy.integration;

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
 * 角色权限集成测试（W3 验收）：
 * admin 可访问后台管理接口；普通用户访问被拒 403；登录响应携带角色码。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RoleAccessControlIT extends AbstractIT {

    private static final long USER_ID = 9301L;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);

        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) VALUES (?, 1, 'plain', ?, '普通用户', 1, 0)",
                USER_ID, encoded);
        // 不绑任何角色/站点
    }

    /**
     * admin 调后台接口 200；普通用户 403；登录响应带角色码。
     */
    @Test
    void adminOnlyEndpointsRejectPlainUser() {
        // admin 正常访问
        String adminToken = login("admin", "admin123");
        HttpHeaders ah = new HttpHeaders();
        ah.set("Authorization", "Bearer " + adminToken);
        ResponseEntity<Map> ok = restTemplate.exchange(
                "/api/system/users?pageNum=1&pageSize=10", HttpMethod.GET, new HttpEntity<>(ah), Map.class);
        assertEquals(0, ok.getBody().get("code"), "admin 应能访问用户管理");

        // 普通用户被拒
        String plainToken = login("plain", "pass123");
        HttpHeaders ph = new HttpHeaders();
        ph.set("Authorization", "Bearer " + plainToken);
        ResponseEntity<Map> denied = restTemplate.exchange(
                "/api/system/users?pageNum=1&pageSize=10", HttpMethod.GET, new HttpEntity<>(ph), Map.class);
        assertEquals(403, denied.getBody().get("code"), "普通用户访问用户管理应被拒 403");

        // 登录响应带角色码
        ResponseEntity<Map> loginResp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"admin\",\"password\":\"admin123\"}",
                        jsonHeaders()), Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) loginResp.getBody().get("data");
        assertNotNull(data.get("roles"), "登录响应应含角色码");
        assertTrue(((List<?>) data.get("roles")).contains("SUPER_ADMIN"),
                "admin 角色码应为 SUPER_ADMIN");
    }

    /**
     * 登录拿 token。
     */
    private String login(String username, String password) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", h), Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "登录失败");
        return (String) data.get("token");
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }
}
