package com.energy.integration;

import com.energy.common.context.TenantContext;
import com.energy.system.dto.MenuVO;
import com.energy.system.service.ISysMenuService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** 真实 PG 验证普通用户菜单模块天花板；隔离租户事务回滚，HTTP/超管另由 ClientMenuScopeIT 覆盖。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15",
        "energy.simulator.enabled=false",
        "energy.bus.enabled=false",
        "mqtt.enabled=false",
        "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional
class MenuEmptyModuleCeilingIT extends AbstractIT {

    @Autowired
    private ISysMenuService menuService;

    private Long tenantId;
    private Long userId;

    @BeforeEach
    void createIsolatedTenant() {
        TenantContext.clear();
        tenantId = jdbcTemplate.queryForObject(
                "INSERT INTO sys_tenant(name) VALUES ('IT-menu-ceiling') RETURNING id", Long.class);
        userId = jdbcTemplate.queryForObject("""
                INSERT INTO sys_user(tenant_id, username, password)
                VALUES (?, ?, 'unused-no-login') RETURNING id
                """, Long.class, tenantId, "IT-menu-ceiling-" + tenantId);
        TenantContext.setTenantId(tenantId);
        TenantContext.setUserId(userId);
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("无模块行：可访问路径和菜单树均为空")
    void noModuleRowsDenyAllPaths() {
        assertTrue(paths().isEmpty(), "无模块不能被解释为不裁剪");
        assertTrue(menuService.visibleMenuTree(userId, tenantId).isEmpty());
    }

    @Test
    @DisplayName("所有模块禁用：即使未过期也不下发路径或菜单树")
    void allDisabledDenyAllPaths() {
        module("dashboard", 0, null);
        module("asset", 0, LocalDateTime.now().plusDays(1));
        assertTrue(paths().isEmpty(), "禁用模块不得恢复全量菜单");
        assertTrue(menuService.visibleMenuTree(userId, tenantId).isEmpty());
    }

    @Test
    @DisplayName("所有模块过期：不下发可访问路径")
    void allExpiredDenyAllPaths() {
        module("dashboard", 1, LocalDateTime.now().minusDays(1));
        module("asset", 1, LocalDateTime.now().minusDays(1));
        assertTrue(paths().isEmpty(), "过期模块不得恢复全量菜单");
    }

    @Test
    @DisplayName("有效 dashboard：正常下发首页且不扩大到其他模块")
    void activeDashboardRemainsVisible() {
        module("dashboard", 1, LocalDateTime.now().plusDays(1));
        assertEquals(List.of("/dashboard"), paths());
        MenuVO dashboard = flatten(menuService.visibleMenuTree(userId, tenantId))
                .filter(node -> "/dashboard".equals(node.getPath())).findFirst().orElseThrow();
        assertNotEquals(Boolean.TRUE, dashboard.getLocked());
    }

    @Test
    @DisplayName("全过期仍保留锁定菜单，不能将其混入可访问路径")
    void expiredTreeRetainsOnlyLockedDashboard() {
        module("dashboard", 1, LocalDateTime.now().minusDays(1));
        assertTrue(paths().isEmpty());
        List<MenuVO> pages = flatten(menuService.visibleMenuTree(userId, tenantId))
                .filter(node -> "C".equals(node.getType())).toList();
        assertEquals(List.of("/dashboard"), pages.stream().map(MenuVO::getPath).toList());
        assertTrue(pages.stream().allMatch(node -> Boolean.TRUE.equals(node.getLocked())));
    }

    @Test
    @DisplayName("本租户无模块：其他租户有效模块不能抬高天花板")
    void anotherTenantsModulesDoNotGrantPaths() {
        Long otherTenantId = jdbcTemplate.queryForObject(
                "INSERT INTO sys_tenant(name) VALUES ('IT-menu-other') RETURNING id", Long.class);
        jdbcTemplate.update("""
                INSERT INTO tenant_module(tenant_id, module_code, module_name, enabled)
                VALUES (?, 'dashboard', 'IT-dashboard', 1)
                """, otherTenantId);
        assertTrue(paths().isEmpty());
    }

    @Test
    @DisplayName("有效与过期并存：只下发有效路径，过期模块保留锁定菜单")
    void mixedModulesKeepExpiryBoundary() {
        module("dashboard", 1, null);
        module("asset", 1, LocalDateTime.now().minusDays(1));
        assertEquals(List.of("/dashboard"), paths());
        List<MenuVO> nodes = flatten(menuService.visibleMenuTree(userId, tenantId)).toList();
        MenuVO sites = nodes.stream().filter(node -> "/asset/sites".equals(node.getPath()))
                .findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, sites.getLocked());
        MenuVO dashboard = nodes.stream().filter(node -> "/dashboard".equals(node.getPath()))
                .findFirst().orElseThrow();
        assertNotEquals(Boolean.TRUE, dashboard.getLocked());
    }

    private List<String> paths() {
        return menuService.visibleMenuPaths(userId, tenantId);
    }

    private void module(String code, int enabled, LocalDateTime expiresAt) {
        jdbcTemplate.update("""
                INSERT INTO tenant_module(tenant_id, module_code, module_name, enabled, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, tenantId, code, "IT-" + code, enabled, expiresAt);
    }

    private static Stream<MenuVO> flatten(List<MenuVO> nodes) {
        return nodes.stream().flatMap(node -> Stream.concat(Stream.of(node), flatten(node.getChildren())));
    }
}
