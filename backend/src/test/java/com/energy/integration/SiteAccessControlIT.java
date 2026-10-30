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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站点越权防护集成测试（W1 验收）：
 * 普通用户带 token 传他人 siteId 查账单/设备 → 业务码 403；
 * 传 null siteId → 只见自己站点数据。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteAccessControlIT extends AbstractIT {

    private static final long SITE_MINE = 9201L;
    private static final long SITE_OTHER = 9202L;
    private static final long USER_ID = 9201L;

    @BeforeEach
    void setUp() {
        // 清理 + 预置：user 只绑 SITE_MINE
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_MINE, SITE_OTHER);
        jdbcTemplate.update("DELETE FROM bill_daily WHERE site_id IN (?, ?)", SITE_MINE, SITE_OTHER);

        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '我的站点', 'factory', 1, 0)",
                SITE_MINE);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '别人站点', 'factory', 1, 0)",
                SITE_OTHER);

        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) VALUES (?, 1, 'victim', ?, '受限用户', 1, 0)",
                USER_ID, encoded);
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (?, ?)", USER_ID, SITE_MINE);

        // 两个站点各放一条账单，验证列表过滤
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, peak_kwh, flat_kwh, valley_kwh, energy_fee, demand_fee, total_fee) "
                        + "VALUES (1, ?, CURRENT_DATE, 100, 40, 30, 30, 65, 38, 103)", SITE_MINE);
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, peak_kwh, flat_kwh, valley_kwh, energy_fee, demand_fee, total_fee) "
                        + "VALUES (1, ?, CURRENT_DATE, 200, 80, 60, 60, 130, 76, 206)", SITE_OTHER);
    }

    /**
     * 越权三连：指定他人 siteId 查日账单/生成账单/查设备 → 全部 403。
     */
    @Test
    void crossSiteAccessIsRejected() {
        String token = login("victim", "pass123");
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);

        // 1. 查他人站点日账单
        ResponseEntity<Map> r1 = restTemplate.exchange(
                "/api/billing/daily?siteId=" + SITE_OTHER, HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertEquals(403, r1.getBody().get("code"), "查他人站点账单应被拒 403");

        // 2. 对他人站点生成日账单
        HttpHeaders post = new HttpHeaders();
        post.setContentType(MediaType.APPLICATION_JSON);
        post.set("Authorization", "Bearer " + token);
        ResponseEntity<Map> r2 = restTemplate.exchange(
                "/api/billing/daily/generate", HttpMethod.POST,
                new HttpEntity<>("{\"siteId\":" + SITE_OTHER + ",\"date\":\"2026-10-28\"}", post), Map.class);
        assertEquals(403, r2.getBody().get("code"), "对他人站点生成账单应被拒 403");

        // 3. 查他人站点设备列表
        ResponseEntity<Map> r3 = restTemplate.exchange(
                "/api/devices?siteId=" + SITE_OTHER, HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertEquals(403, r3.getBody().get("code"), "查他人站点设备应被拒 403");
    }

    /**
     * 不传 siteId 时按可见集合过滤：只见自己站点的账单。
     */
    @Test
    void listWithoutSiteIdFiltersToVisible() {
        String token = login("victim", "pass123");
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);

        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/billing/daily", HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertEquals(0, resp.getBody().get("code"));
        @SuppressWarnings("unchecked")
        Map<String, Object> page = (Map<String, Object>) resp.getBody().get("data");
        assertEquals(1L, ((Number) page.get("total")).longValue(),
                "只见自己站点的 1 条账单，不应看到他人站点的");
    }

    /**
     * dashboard 无参聚合端点的设备级隔离（P0 回归）：victim 只绑 SITE_MINE，
     * 两站点各放一台充电桩后，/dashboard/chargers 只能见到自己站点的桩。
     * 修复前 devicesByCategory 不叠加可见集合过滤，普通用户能看到全部站点的设备。
     */
    @Test
    void dashboardChargersFilterToVisibleSites() {
        // 两站点各一台充电桩（product_id=4 为 V2 种子的充电桩物模型）
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn LIKE 'IT-P0-%'");
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (9211, 1, ?, 4, 'IT-P0-CHG-MINE', '我的桩', 'mqtt', 'online', 0)", SITE_MINE);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (9212, 1, ?, 4, 'IT-P0-CHG-OTHER', '别人的桩', 'mqtt', 'online', 0)", SITE_OTHER);

        String token = login("victim", "pass123");
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + token);

        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/dashboard/chargers", HttpMethod.GET, new HttpEntity<>(h), Map.class);
        assertEquals(0, resp.getBody().get("code"));
        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> chargers =
                (java.util.List<Map<String, Object>>) resp.getBody().get("data");
        assertTrue(chargers.stream().noneMatch(c -> String.valueOf(c.get("code")).contains("别人的桩")),
                "不应看到他人站点的充电桩");
        assertTrue(chargers.stream().anyMatch(c -> String.valueOf(c.get("code")).contains("我的桩")),
                "应看到自己站点的充电桩");

        jdbcTemplate.update("DELETE FROM device_instance WHERE sn LIKE 'IT-P0-%'");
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
}
