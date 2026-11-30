package com.energy.system.service;

import com.energy.common.config.ModuleAccessRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 积木注册表一致性（漂移防线）：种子菜单路径可解析、模块声明的 API 都被规则覆盖且含本模块码、
 * free/premium 划分与商业模型一致。新增积木漏登记任何一处，这里直接失败。
 */
class ModuleCatalogTest {

    /** 迁移种子里的全部 C 菜单路径（V20/V27/V31/V32/V33/V39/V40，与 ModulePathRegistryTest 同源） */
    private static final List<String> SEEDED_C_PATHS = List.of(
            "/dashboard",
            "/platform", "/strategy/energy-storage", "/energy/analysis", "/revenue/report", "/alert/center",
            "/evcs/dashboard", "/evcs/chargers", "/evcs/storage", "/evcs/revenue",
            "/vpp/signing", "/vpp/dispatch", "/vpp/settlement",
            "/admin/products", "/admin/ocpp", "/asset/sites", "/asset/devices", "/asset/wizard",
            "/admin/users", "/admin/licenses", "/system/roles", "/system/user-sites", "/alert/rules",
            "/asset/tariff", "/org/users", "/org/roles", "/system/white-label", "/admin/operation-logs",
            "/workorders", "/reports", "/admin/dashboard-designer",
            "/carbon", "/demand", "/oneline", "/oneline-view",
            "/compute/points");

    private static final List<String> ENTERPRISE_C_PATHS = List.of(
            "/admin/enterprise-models",
            "/admin/domain-capabilities");

    @Test
    @DisplayName("种子全部 C 菜单路径都能被 ModuleCatalog.moduleOf 解析")
    void everySeededPathResolves() {
        for (String path : SEEDED_C_PATHS) {
            assertTrue(ModuleCatalog.moduleOf(path).isPresent(), "菜单路径未登记积木: " + path);
        }
        for (String path : ENTERPRISE_C_PATHS) {
            assertTrue(ModuleCatalog.moduleOf(path).isPresent(), "菜单路径未登记积木: " + path);
        }
    }

    @Test
    @DisplayName("规则表引用的模块码必须全部在 ModuleCatalog 注册（复审 P2-9：拼错码 → enabled.contains 永假 → 全员 403 无告警）")
    void ruleReferencedModulesAllRegistered() {
        var unregistered = new java.util.TreeSet<>(ModuleAccessRules.referencedModules());
        ModuleCatalog.all().forEach(def -> unregistered.remove(def.code()));
        assertTrue(unregistered.isEmpty(),
                "ModuleAccessRules 引用了未注册模块码（拼写错误?）: " + unregistered);
    }

    @Test
    @DisplayName("模块声明的每个 API 模式都被规则覆盖且包含本模块码")
    void apiPatternsCoveredWithOwnModule() {
        for (ModuleCatalog.ModuleDef def : ModuleCatalog.all()) {
            assertFalse(def.apiPatterns().isEmpty(), "积木 " + def.code() + " 未声明任何 API");
            for (String pattern : def.apiPatterns()) {
                assertTrue(ModuleAccessRules.isCovered("GET", pattern) && ModuleAccessRules.isCovered("POST", pattern),
                        def.code() + " 的 API 未被规则覆盖: " + pattern);
                // 读或写任一方法含本模块码即视为归属（读 pub 的模式写端必含 admin 等）
                Set<String> getReq = ModuleAccessRules.requiredModules("GET", pattern);
                Set<String> postReq = ModuleAccessRules.requiredModules("POST", pattern);
                boolean owned = (getReq != null && getReq.contains(def.code()))
                        || (postReq != null && postReq.contains(def.code()));
                assertTrue(owned,
                        def.code() + " 的 API " + pattern + " 规则未包含本模块: get=" + getReq + " post=" + postReq);
            }
        }
    }

    @Test
    @DisplayName("tier 划分：基础盘免费（dashboard/alert/admin/energy），高阶付费（其余 9 个）")
    void tierSplit() {
        Set<String> free = Set.of("dashboard", "alert", "admin", "energy", "asset");
        for (ModuleCatalog.ModuleDef def : ModuleCatalog.all()) {
            assertEquals(free.contains(def.code()) ? ModuleCatalog.Tier.FREE : ModuleCatalog.Tier.PREMIUM,
                    def.tier(), "积木 tier 与商业模型不符: " + def.code());
        }
        assertEquals(free.size() + 11, ModuleCatalog.all().size(), "积木总数应为 16（5 免费 + 11 付费）");
    }

    @Test
    @DisplayName("moduleOf 精确路径优先于前缀：/admin/dashboard-designer 归 bigscreen（漂移修正）")
    void exactPathWinsOverPrefix() {
        assertEquals("bigscreen", ModuleCatalog.moduleOf("/admin/dashboard-designer").orElseThrow());
        assertEquals("asset", ModuleCatalog.moduleOf("/asset/sites").orElseThrow());
        assertEquals("alert", ModuleCatalog.moduleOf("/alert/rules").orElseThrow());
    }
}
