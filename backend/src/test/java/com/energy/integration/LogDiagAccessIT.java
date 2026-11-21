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

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 日志诊断出口的 HTTP 权限负向验证：SUPER_ADMIN 可发现工具，普通用户 403。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "energy.logdiag.enabled=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class LogDiagAccessIT extends AbstractIT {

    private static final long USER_ID = 9350L;
    private String plainUsername;

    @BeforeEach
    void setUp() {
        plainUsername = "logdiag_plain_" + UUID.randomUUID().toString().substring(0, 8);
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) VALUES (?, 1, ?, ?, '日志诊断普通用户', 1, 0)",
                USER_ID, plainUsername, encoded);
    }

    @Test
    void toolsRequireSuperAdmin() {
        String adminToken = login("admin", "admin123");
        HttpHeaders ah = new HttpHeaders();
        ah.set("Authorization", "Bearer " + adminToken);
        ResponseEntity<Map> ok = restTemplate.exchange(
                "/api/system/logdiag/tools", HttpMethod.GET, new HttpEntity<>(ah), Map.class);
        assertEquals(0, ok.getBody().get("code"), "SUPER_ADMIN 应可发现工具");

        String plainToken = login(plainUsername, "pass123");
        HttpHeaders ph = new HttpHeaders();
        ph.set("Authorization", "Bearer " + plainToken);
        ResponseEntity<Map> denied = restTemplate.exchange(
                "/api/system/logdiag/tools", HttpMethod.GET, new HttpEntity<>(ph), Map.class);
        assertEquals(403, denied.getBody().get("code"), "普通用户访问日志诊断工具应被拒 403");
    }

    @Test
    void diagnoseAndEgressRejectPlainUser() {
        String plainToken = login(plainUsername, "pass123");
        HttpHeaders ph = new HttpHeaders();
        ph.set("Authorization", "Bearer " + plainToken);
        ph.setContentType(MediaType.APPLICATION_JSON);
        // POST /diagnose：普通用户无 SUPER_ADMIN 权限，403 且不触发扫描
        ResponseEntity<Map> diag = restTemplate.exchange(
                "/api/system/logdiag/diagnose", HttpMethod.POST,
                new HttpEntity<>("{}", ph), Map.class);
        assertEquals(403, diag.getBody().get("code"), "普通用户调用日志诊断应被拒 403");
        // POST /egress/send：同一权限门，外发更不允许普通用户触达
        ResponseEntity<Map> egress = restTemplate.exchange(
                "/api/system/logdiag/egress/send", HttpMethod.POST,
                new HttpEntity<>("{}", ph), Map.class);
        assertEquals(403, egress.getBody().get("code"), "普通用户触发日志外发应被拒 403");
    }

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
}
