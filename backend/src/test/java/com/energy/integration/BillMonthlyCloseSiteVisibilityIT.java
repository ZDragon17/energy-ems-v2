package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BillMonthlyCloseSiteVisibilityIT extends AccessITBase {

    private static final String PASSWORD = "close-pass";
    private static final YearMonth MONTH = YearMonth.now().minusMonths(2);
    private static final String METER_SCOPE = "[\"CLOSE-IT-METER\"]";
    private final String username = "close-admin-" + UUID.randomUUID();
    private Long tenantId;
    private Long roleId;
    private Long userId;
    private Long visibleSiteId;

    @BeforeEach
    void setUp() {
        tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id",
                Long.class, username);
        visibleSiteId = insertSite("封账-可见站点");
        roleId = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES "
                + "(?,'admin','租户管理员','TENANT') RETURNING id", Long.class, tenantId);
        for (String module : List.of("revenue", "asset", "dashboard")) {
            jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,?,?,1)",
                    tenantId, module, module);
        }
        userId = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) "
                + "VALUES (?,?,?,true) RETURNING id", Long.class, tenantId, username,
                new BCryptPasswordEncoder().encode(PASSWORD));
        jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", userId, roleId);
    }

    @Test
    void restrictedAdminCanCloseOnlyVisibleSiteBills() {
        long visibleBillId = insertConfirmedBill(visibleSiteId);
        String token = login(username, PASSWORD);
        // 租户管理员的可见集合在登录时写入会话。第二个站点只出现在测试库中，
        // 用来验证当前会话仍局限于登录时可见站点的封账行为。
        long hiddenSiteId = insertSite("封账-会话不可见站点");
        long hiddenBillId = insertConfirmedBill(hiddenSiteId);

        var denied = post("/api/billing/monthly/" + hiddenBillId + "/close", Map.of(), token);
        assertEquals(403, denied.getStatusCode().value(), () -> String.valueOf(denied.getBody()));
        assertEquals("无权访问站点: " + hiddenSiteId, denied.getBody().get("message"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM billing_period WHERE site_id = ?", Integer.class, hiddenSiteId));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT billing_period_id FROM bill_monthly WHERE id = ?", Long.class, hiddenBillId));

        var allowed = post("/api/billing/monthly/" + visibleBillId + "/close", Map.of(), token);
        assertEquals(0, code(allowed), () -> String.valueOf(allowed.getBody()));
        assertEquals("locked", jdbcTemplate.queryForObject("SELECT p.status FROM billing_period p "
                + "JOIN bill_monthly b ON b.billing_period_id = p.id WHERE b.id = ?", String.class, visibleBillId));
    }

    private long insertSite(String name) {
        return jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                Long.class, tenantId, name);
    }

    private long insertConfirmedBill(long siteId) {
        for (LocalDate day = MONTH.atDay(1); !day.isAfter(MONTH.atEndOfMonth()); day = day.plusDays(1)) {
            jdbcTemplate.update("INSERT INTO bill_daily(tenant_id,site_id,bill_date,kwh,peak_kwh,flat_kwh,valley_kwh,"
                    + "energy_fee,demand_fee,total_fee,meter_scope) VALUES (?,?,?,100,40,30,30,60,0,60,?)",
                    tenantId, siteId, day, METER_SCOPE);
        }
        int days = MONTH.lengthOfMonth();
        return jdbcTemplate.queryForObject("INSERT INTO bill_monthly(tenant_id,site_id,bill_month,kwh,energy_fee,"
                + "demand_fee,total_fee,status,meter_scope) VALUES (?,?,?,?,?,0,?,'confirmed',?) RETURNING id",
                Long.class, tenantId, siteId, MONTH.toString(), 100 * days, 60 * days, 60 * days, METER_SCOPE);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM bill_monthly WHERE tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM bill_daily WHERE tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM billing_period WHERE tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        jdbcTemplate.update("DELETE FROM site WHERE tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenantId);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
    }
}
