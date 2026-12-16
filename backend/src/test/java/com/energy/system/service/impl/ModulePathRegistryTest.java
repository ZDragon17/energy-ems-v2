package com.energy.system.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 菜单路径 → 模块 映射漂移防线（异构复审 P2-5）：
 * 断言迁移种子（V20/V27/V31/V32/V33）里全部 C 菜单路径都能被 {@code moduleOf} 解析出模块——
 * 新增菜单漏登记这里直接失败，杜绝「菜单对普通模块角色不可见」的双表漂移。
 */
class ModulePathRegistryTest {

    /** 全部迁移种子里的 C 菜单路径（与 V20/…/V42 的 INSERT 对齐，新增菜单须同步） */
    private static final List<String> SEEDED_C_PATHS = List.of(
            // V20
            "/dashboard",
            // V40
            "/platform",
            "/strategy/energy-storage", "/energy/analysis", "/revenue/report", "/alert/center",
            "/evcs/dashboard", "/evcs/chargers", "/evcs/storage", "/evcs/revenue",
            "/vpp/signing", "/vpp/dispatch", "/vpp/settlement",
            // V102（UX 重构：月结/回款流程从收益报表页签拆为独立页面）
            "/billing/monthly",
            "/admin/products", "/asset/sites", "/asset/devices", "/asset/wizard",
            // V39
            "/admin/licenses", "/alert/rules", "/asset/tariff", "/org/users", "/org/roles",
            "/admin/operation-logs",
            // V50（用户/角色/站点绑定收敛到租户自服务 org 域，平台侧菜单摘除）
            "/org/user-sites",
            // V51（平台侧运营管理回归：平台自己的 用户/角色/菜单 管理）
            "/admin/users", "/admin/roles", "/admin/menus",
            // V53（平台侧模板库入口：告警规则模板/电价方案模板管理）
            "/admin/alert-templates", "/admin/tariff-templates",
            // V27
            "/workorders",
            // V31
            "/reports", "/admin/dashboard-designer",
            // V32
            "/carbon", "/demand",
            // V33
            "/oneline", "/oneline-view",
            // V46
            "/compute/points",
            // V96
            "/admin/enterprise-models",
            // V97
            "/admin/domain-capabilities");

    @Test
    @DisplayName("种子全部 C 菜单路径都能解析出模块（漏登记即失败）")
    void everySeededPathResolvesToModule() {
        for (String path : SEEDED_C_PATHS) {
            Optional<String> module = SysMenuServiceImpl.moduleOf(path);
            assertTrue(module.isPresent(), "菜单路径未登记 moduleOf: " + path);
            assertTrue(!module.get().isBlank(), "模块码为空: " + path);
        }
    }

    @Test
    @DisplayName("归属抽查：工单→workorder、报表/碳/需量/一次图→energy、后台→admin")
    void spotCheckMappings() {
        assertEquals(Optional.of("workorder"), SysMenuServiceImpl.moduleOf("/workorders"));
        assertEquals(Optional.of("reports"), SysMenuServiceImpl.moduleOf("/reports"));
        assertEquals(Optional.of("carbon"), SysMenuServiceImpl.moduleOf("/carbon"));
        assertEquals(Optional.of("demand"), SysMenuServiceImpl.moduleOf("/demand"));
        assertEquals(Optional.of("oneline"), SysMenuServiceImpl.moduleOf("/oneline"));
        assertEquals(Optional.of("oneline"), SysMenuServiceImpl.moduleOf("/oneline-view"));
        assertEquals(Optional.of("bigscreen"), SysMenuServiceImpl.moduleOf("/admin/dashboard-designer")); // 设计器属大屏积木
        assertEquals(Optional.of("storage"), SysMenuServiceImpl.moduleOf("/strategy/energy-storage"));
    }

    @Test
    @DisplayName("未知路径返回 empty（调用方裁剪跳过）")
    void unknownPathEmpty() {
        assertEquals(Optional.empty(), SysMenuServiceImpl.moduleOf("/not-exist"));
    }
}
