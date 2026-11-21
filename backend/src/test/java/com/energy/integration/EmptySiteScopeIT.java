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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 未绑定任何站点的账号（可见站点集为空）：站点级数据一律不可见（fail-closed）。
 *
 * <p>回归：告警规则 / 告警记录列表曾写成「可见集非空才过滤」，空集时退化为不过滤，
 * 无站点账号能看到本租户全部站点的规则与告警。与设备/账单列表的 {@code IN (-1)} 口径对齐。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EmptySiteScopeIT extends AbstractIT {

    private static final long USER_ID = 9501L;
    private static final long SITE_ID = 9501L;
    private static final long SITE_RULE_ID = 9501L;
    private static final long GLOBAL_RULE_ID = 9502L;

    @BeforeEach
    void setUp() {
        clean();
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '空集测试站点', 'factory', 1, 0)",
                SITE_ID);
        // 不写 user_site：该账号可见站点集为空（非 admin，visible != null）
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?, 1, 'nosite_user', ?, '无站点用户', 1, 0)",
                USER_ID, encoded);
        jdbcTemplate.update(
                "INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, enabled) "
                        + "VALUES (?, 1, ?, NULL, 'testScope', 'gt', 1, 'info', 1), "
                        + "(?, 1, NULL, NULL, 'testScope', 'gt', 2, 'info', 1)",
                SITE_RULE_ID, SITE_ID, GLOBAL_RULE_ID);
        jdbcTemplate.update(
                "INSERT INTO alert_record (tenant_id, site_id, rule_id, level, metric, value, message, status) "
                        + "VALUES (1, ?, ?, 'info', 'testScope', 5, '空集测试告警', 'active')",
                SITE_ID, SITE_RULE_ID);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM alert_record WHERE rule_id IN (?, ?)", SITE_RULE_ID, GLOBAL_RULE_ID);
        jdbcTemplate.update("DELETE FROM alert_rule WHERE id IN (?, ?)", SITE_RULE_ID, GLOBAL_RULE_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE_ID);
    }

    @Test
    @SuppressWarnings("unchecked")
    void alertRulesOnlyShowTenantFallbackRules() {
        Map<String, Object> body = get("/api/alert/rules", login());
        List<Map<String, Object>> rules = (List<Map<String, Object>>) body.get("data");
        List<Long> ids = rules.stream().map(r -> ((Number) r.get("id")).longValue()).toList();
        assertTrue(ids.contains(GLOBAL_RULE_ID), "「全部站点」兜底规则属租户级配置，应可见");
        assertFalse(ids.contains(SITE_RULE_ID), "未绑定站点的账号不应看到站点级规则");
        assertTrue(rules.stream().allMatch(r -> r.get("siteId") == null), "只应返回兜底规则");
    }

    @Test
    @SuppressWarnings("unchecked")
    void alertRecordsHideSiteRecords() {
        Map<String, Object> body = get("/api/alert/records?page=1&size=100", login());
        Map<String, Object> page = (Map<String, Object>) body.get("data");
        assertEquals(0, ((Number) page.get("total")).intValue(), "未绑定站点的账号不应看到任何站点告警");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> get(String url, String token) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);
        ResponseEntity<Map> resp = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertEquals(0, resp.getBody().get("code"), "接口应成功: " + resp.getBody());
        return resp.getBody();
    }

    private String login() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"nosite_user\",\"password\":\"pass123\"}", h), Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "登录失败: " + resp.getBody());
        return (String) data.get("token");
    }
}
