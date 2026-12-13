package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 复审 M-11：OCPP 管理/命令 API 权限口径收敛回归（仅平台超管可调）。
 *
 * <p>构造「客户租户 + 租户 admin 锚点角色(TENANT scope) + 已开通 evcs/admin 模块」的
 * 真实登录会话，确保租户 admin 能通过模块门（{@code /api/ocpp/** = evcs|admin}），
 * 从而「被拒」只可能来自控制器的 {@code @SaCheckRole("SUPER_ADMIN")}。
 * 撤销收敛（改回 {"SUPER_ADMIN","admin"} OR）后租户 admin 会放行 → 403 断言立即失败。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15",
        "energy.simulator.enabled=false",
        "energy.bus.enabled=false",
        "mqtt.enabled=false",
        "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000",
        "energy.ocpp.compensation-enabled=false",
        "energy.ocpp.receipt-purge-enabled=false",
        "energy.tenant-module.cache-ttl-seconds=0"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OcppSuperAdminOnlyIT extends AbstractIT {

    private static final long TENANT_ID = 9801L;
    private static final long TENANT_ROLE_ID = 9801L;
    private static final long TENANT_USER_ID = 9801L;

    private String superAdminToken;
    private String tenantAdminToken;

    @BeforeEach
    void setUp() {
        clean();
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?, 'M11定界租户', 1, 0)", TENANT_ID);
        jdbcTemplate.update("""
                INSERT INTO sys_role (id, tenant_id, code, name, scope, deleted)
                VALUES (?, ?, 'admin', '租户管理员', 'TENANT', 0)
                """, TENANT_ROLE_ID, TENANT_ID);
        jdbcTemplate.update("""
                INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted)
                VALUES (?, ?, 'm11_tenant_admin', ?, '租户管理员', 1, 0)
                """, TENANT_USER_ID, TENANT_ID, encoded);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)",
                TENANT_USER_ID, TENANT_ROLE_ID);
        // 开通 evcs + admin：让租户 admin 通过模块门，使被拒只能来自 @SaCheckRole("SUPER_ADMIN")
        jdbcTemplate.update("""
                INSERT INTO tenant_module (tenant_id, module_code, module_name, enabled)
                VALUES (?, 'evcs', '光储充运营', 1), (?, 'admin', '平台管理', 1)
                """, TENANT_ID, TENANT_ID);

        superAdminToken = login("admin", "admin123");
        tenantAdminToken = login("m11_tenant_admin", "pass123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", TENANT_USER_ID);
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", TENANT_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", TENANT_USER_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", TENANT_ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", TENANT_ID);
    }

    @Test
    @DisplayName("M-11：租户 admin 调 OCPP 管理 API 被角色门拒（403 无所需角色），SUPER_ADMIN 可调")
    void ocppAdminApiRejectsTenantAdmin() {
        Map<String, Object> denied = get("/api/ocpp/charge-points?page=1&size=20", tenantAdminToken);
        assertEquals(403, ((Number) denied.get("code")).intValue(),
                "租户 admin 不得调用 OCPP 管理 API（撤销 @SaCheckRole 收敛即失败）");
        assertEquals("无所需角色", denied.get("message"),
                "拒绝必须来自 @SaCheckRole(\"SUPER_ADMIN\")，而非功能模块门");

        Map<String, Object> ok = get("/api/ocpp/charge-points?page=1&size=20", superAdminToken);
        assertEquals(0, ((Number) ok.get("code")).intValue(), "SUPER_ADMIN 应能调用 OCPP 管理 API");
    }

    @Test
    @DisplayName("M-11：租户 admin 调 OCPP 远程命令 API 被角色门拒（403 无所需角色）")
    void ocppCommandApiRejectsTenantAdmin() {
        String url = "/api/ocpp/charge-points/CP-NONE/commands/clear-cache";
        Map<String, Object> denied = post(url, "{}", tenantAdminToken);
        assertEquals(403, ((Number) denied.get("code")).intValue(),
                "租户 admin 不得下发 OCPP 远程命令（撤销 @SaCheckRole 收敛即失败）");
        assertEquals("无所需角色", denied.get("message"));

        // SUPER_ADMIN 不应被角色门拒绝（后续可能因桩未绑定回 404，但绝不是「无所需角色」）
        Map<String, Object> superResp = post(url, "{}", superAdminToken);
        assertNotEquals("无所需角色", superResp.get("message"),
                "SUPER_ADMIN 必须能通过 @SaCheckRole(\"SUPER_ADMIN\") 角色门");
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
                new HttpEntity<>("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", h),
                Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "登录失败: " + resp.getBody());
        return (String) data.get("token");
    }
}
