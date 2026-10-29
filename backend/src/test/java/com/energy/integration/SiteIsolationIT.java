package com.energy.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站点数据隔离测试：userA 只绑 site1，userB 只绑 site2，互不可见对方站点。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteIsolationIT extends AbstractIT {

    private static final long SITE1_ID = 9101L;
    private static final long SITE2_ID = 9102L;
    private static final long USER_A_ID = 9101L;
    private static final long USER_B_ID = 9102L;

    @Autowired
    private BCryptPasswordEncoder passwordEncoder;

    /**
     * 预置两个站点 + 两个普通用户 + 各自绑定关系。
     */
    @BeforeEach
    void setUp() {
        // 清理
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id IN (?, ?)", USER_A_ID, USER_B_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id IN (?, ?)", USER_A_ID, USER_B_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE1_ID, SITE2_ID);

        // 两个站点
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '隔离站点A', 'factory', 1, 0)",
                SITE1_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '隔离站点B', 'evcs', 1, 0)",
                SITE2_ID);

        // 两个普通用户（密码均为 pass123）
        String encoded = passwordEncoder.encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) VALUES (?, 1, 'userA', ?, '用户A', 1, 0)",
                USER_A_ID, encoded);
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) VALUES (?, 1, 'userB', ?, '用户B', 1, 0)",
                USER_B_ID, encoded);

        // 绑定：userA → site1；userB → site2
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (?, ?)", USER_A_ID, SITE1_ID);
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (?, ?)", USER_B_ID, SITE2_ID);
    }

    /**
     * userA 登录后只能看到 site1，看不到 site2；userB 反之。
     */
    @Test
    void usersCannotSeeEachOthersSites() {
        List<Map<String, Object>> sitesA = loginAndListSites("userA", "pass123");
        List<Map<String, Object>> sitesB = loginAndListSites("userB", "pass123");

        // userA 应看到 site1，不应看到 site2
        assertTrue(sitesA.stream().anyMatch(s -> "隔离站点A".equals(s.get("name"))),
                "userA 应能看到自己绑定的站点A");
        assertFalse(sitesA.stream().anyMatch(s -> "隔离站点B".equals(s.get("name"))),
                "userA 不应看到 userB 的站点B");

        // userB 应看到 site2，不应看到 site1
        assertTrue(sitesB.stream().anyMatch(s -> "隔离站点B".equals(s.get("name"))),
                "userB 应能看到自己绑定的站点B");
        assertFalse(sitesB.stream().anyMatch(s -> "隔离站点A".equals(s.get("name"))),
                "userB 不应看到 userA 的站点A");
    }

    /**
     * 登录并拉取 /api/sites 列表，返回 records 数组。
     *
     * @param username 登录名
     * @param password 明文密码
     * @return 当前用户可见的站点记录列表
     */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> loginAndListSites(String username, String password) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> loginResp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", h),
                Map.class);
        Map<String, Object> data = (Map<String, Object>) loginResp.getBody().get("data");
        assertNotNull(data, username + " 登录失败");
        String token = (String) data.get("token");
        assertNotNull(token, username + " 登录后 token 为空");

        HttpHeaders auth = new HttpHeaders();
        auth.set("Authorization", "Bearer " + token);
        ResponseEntity<Map> sitesResp = restTemplate.exchange(
                "/api/sites?pageNum=1&pageSize=50", HttpMethod.GET,
                new HttpEntity<>(auth), Map.class);
        assertEquals(0, sitesResp.getBody().get("code"), username + " 查询站点列表应成功");
        Map<String, Object> page = (Map<String, Object>) sitesResp.getBody().get("data");
        return (List<Map<String, Object>>) page.get("records");
    }
}

