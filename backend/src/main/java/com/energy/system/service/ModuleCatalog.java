package com.energy.system.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 功能模块注册表（单一来源）：模块码 → 名称/功能域分组/层级/菜单归属/API 依赖。
 *
 * <p><b>为什么存在</b>：模块归属此前散落三处（SysMenuServiceImpl.moduleOf 手写 if 链、
 * ModuleAccessRules 规则表、登录 modules 查询），新增菜单漏登记即漂移（异构复审 P2-5）。
 * 本类是唯一权威：菜单归属由 {@link #moduleOf} 派生；tier 是免费/付费分层的判定依据
 * （{@code LicenseService}）；group 是平台侧「功能模块」分组清单（抽屉/向导）的渲染分组；
 * ModuleAccessRules 保留方法敏感（read/write）的精细规则，
 * 但 {@code ModulePathRegistryTest} 断言每个模块声明的 apiPatterns 都被规则覆盖且含本模块码。</p>
 *
 * <p><b>新增模块的步骤</b>：① 在 {@link #MODULES} 登记一条；② ModuleAccessRules 补 API 规则；
 * ③ 菜单种子补 sys_menu 行；④ ModulePathRegistryTest 与 ModuleCatalogTest 自动防漂移。</p>
 */
public final class ModuleCatalog {

    public enum Tier { FREE, PREMIUM }

    /**
     * 功能模块定义。
     *
     * @param code       模块码（tenant_module.module_code / 登录 modules 一致）
     * @param name       中文名
     * @param tier       FREE=基础免费，PREMIUM=高阶付费（需授权且在有效期内）
     * @param group      平台侧分组展示用功能域（基础功能/储能运营/收益分析/能碳管理/设备可视化/运维保障/新能源运营/展示大屏）
     * @param menuPaths  菜单页精确路径（sys_menu C 节点 path）
     * @param menuPrefixes 菜单目录前缀（M 节点）
     * @param apiPatterns 该模块依赖的核心 API 模式（ModuleAccessRules 同款 Ant 风格，测试断言用）
     */
    public record ModuleDef(String code, String name, Tier tier, String group,
                            List<String> menuPaths, List<String> menuPrefixes,
                            List<String> apiPatterns) {
    }

    private static final List<ModuleDef> MODULES = List.of(
            new ModuleDef("dashboard", "监控概览", Tier.FREE, "基础功能",
                    List.of("/dashboard"), List.of(),
                    List.of("/api/revenue/overview", "/api/revenue/power-curve", "/api/revenue/energy-composition",
                            "/api/alert/records/**")),
            new ModuleDef("alert", "告警中心", Tier.FREE, "基础功能",
                    List.of("/alert/center", "/alert/rules"), List.of(),
                    List.of("/api/alert/records/**")),
            new ModuleDef("asset", "资产自助", Tier.FREE, "基础功能",
                    // 站点/设备是客户租户自有资产（用户定界：平台仅代管演示），自助维护归客户；
                    // 电价方案绑定站点（客户自己的计费配置，配错只影响自身结算，服务层有可见性守卫）。
                    // 组织管理（用户/角色）与用户-站点绑定是客户侧自服务（org 域，随资产自助下放）。
                    // API 依赖与 admin 共享（规则表 admin+asset 双归属）
                    List.of("/asset/sites", "/asset/devices", "/asset/wizard", "/asset/tariff",
                            "/org/users", "/org/roles", "/org/user-sites"), List.of(),
                    List.of("/api/sites/**", "/api/devices/**", "/api/device-auth/devices/**/keys",
                            "/api/device-auth/keys/**", "/api/tariff/**", "/api/users/*/sites")),
            // admin=平台管理门禁标记（FREE，随租户种子预置）：供平台侧后台/授权接口做模块门禁，
            // 不是租户可用的产品功能，面向租户的目录/授权清单一律隐藏（tenantVisible 过滤）。
            // 平台侧运营管理面：客户/产品/授权/日志/大屏 + 平台自己的 用户/角色/菜单 管理；
            // 租户侧 用户/角色/站点绑定 仍在 org 域自服务（资产自助下放），不在此登记。
            new ModuleDef("admin", "平台管理", Tier.FREE, "平台管理",
                    List.of("/platform", "/platform/tenants", "/admin/products",
                            "/admin/ocpp",
                            "/admin/device-types", "/admin/manufacturers",
                            "/admin/licenses", "/admin/operation-logs",
                            "/admin/users", "/admin/roles", "/admin/menus",
                            "/admin/alert-templates", "/admin/tariff-templates",
                            "/admin/enterprise-models",
                            "/admin/domain-capabilities"),
                    List.of("/system"),
                    List.of("/api/system/**", "/api/devices/products/**",
                            "/api/white-label", "/api/operation-logs/**",
                            "/api/users/**", "/api/tenants/**", "/api/enterprise/**")),
            new ModuleDef("energy", "能耗分析", Tier.FREE, "基础功能",
                    List.of("/energy/analysis"), List.of(),
                    List.of("/api/dashboard/energy-ranking", "/api/ai/pv-forecast", "/api/ai/load-forecast",
                            "/api/ai/forecast/**")),
            new ModuleDef("storage", "储能策略", Tier.PREMIUM, "储能与收益",
                    List.of("/strategy/energy-storage"), List.of(),
                    List.of("/api/ai/dispatch/**", "/api/ai/insight", "/api/devices/strategy",
                            "/api/devices/*/strategy/**")),
            new ModuleDef("compute", "虚拟电表", Tier.PREMIUM, "能碳与可视化",
                    List.of("/compute/points"), List.of(),
                    List.of("/api/computed-points/**")),
            new ModuleDef("revenue", "收益结算", Tier.PREMIUM, "储能与收益",
                    List.of("/revenue/report", "/billing/monthly"), List.of(),
                    List.of("/api/revenue/**", "/api/billing/**")),
            new ModuleDef("reports", "报表中心", Tier.PREMIUM, "储能与收益",
                    List.of("/reports"), List.of(),
                    List.of("/api/reports/**")),
            new ModuleDef("carbon", "能碳报表", Tier.PREMIUM, "能碳与可视化",
                    List.of("/carbon"), List.of(),
                    List.of("/api/carbon/**")),
            new ModuleDef("demand", "需量分析", Tier.PREMIUM, "能碳与可视化",
                    List.of("/demand"), List.of(),
                    List.of("/api/demand/**")),
            new ModuleDef("oneline", "一次图", Tier.PREMIUM, "能碳与可视化",
                    List.of("/oneline", "/oneline-view"), List.of(),
                    List.of("/api/oneline/**")),
            new ModuleDef("workorder", "运维工单", Tier.PREMIUM, "新能源运营",
                    List.of("/workorders"), List.of(),
                    List.of("/api/work-orders/**")),
            new ModuleDef("evcs", "光储充", Tier.PREMIUM, "新能源运营",
                    List.of("/evcs/dashboard", "/evcs/chargers", "/evcs/storage", "/evcs/revenue"),
                    List.of("/evcs"),
                    List.of("/api/dashboard/evcs-*", "/api/dashboard/chargers", "/api/evcs/**")),
            new ModuleDef("vpp", "虚拟电厂", Tier.PREMIUM, "新能源运营",
                    List.of("/vpp/signing", "/vpp/dispatch", "/vpp/settlement"), List.of("/vpp"),
                    List.of("/api/vpp/**")),
            new ModuleDef("bigscreen", "数据大屏", Tier.PREMIUM, "数据大屏",
                    // /bigscreen 是运行态入口：无 sys_menu C 节点（不写菜单迁移），由
                    // SysMenuServiceImpl.visibleMenuPaths 从模块/菜单授权关系派生下发；
                    // /bigscreen/designer 是设计器 C 节点（V64 起划归订阅租户的管理页，
                    // 编辑的是本租户大屏数据；平台超管经深链支持，侧栏不再持有入口）。
                    // /admin/dashboard-designer 是 V31 种子的历史路径（V64 前菜单/角色分配/深链
                    // 仍可能引用），保留登记为别名，保证种子路径可解析到积木。
                    List.of("/bigscreen/designer", "/admin/dashboard-designer", "/bigscreen"), List.of(),
                    List.of("/api/dashboard/site-revenue-ranking", "/api/dashboards/**"))
    );

    private static final Map<String, ModuleDef> BY_CODE =
            MODULES.stream().collect(Collectors.toMap(ModuleDef::code, Function.identity()));

    private ModuleCatalog() {
    }

    /** 全部功能模块定义（授权管理页/测试遍历用）。 */
    public static List<ModuleDef> all() {
        return MODULES;
    }

    /**
     * 面向租户可见的功能模块清单：隐藏平台管理门禁标记（admin）。
     *
     * <p>admin 是权限模型里的平台管理门禁（FREE 随租户预置，放行平台侧 API），不是租户可开通的产品功能；
     * 目录/授权/开通向导/抽屉一律用它渲染，避免客户侧出现「平台管理」这类平台职能项。</p>
     */
    public static List<ModuleDef> tenantVisible() {
        return MODULES.stream().filter(d -> !"admin".equals(d.code())).toList();
    }

    /** 按模块码取定义。 */
    public static Optional<ModuleDef> byCode(String code) {
        return Optional.ofNullable(BY_CODE.get(code));
    }

    /**
     * 菜单路径 → 模块码：精确路径优先，其次目录前缀（最长前缀优先）。
     *
     * @param path sys_menu C 节点 path（如 /dashboard、/admin/dashboard-designer）
     * @return 模块码；未登记返回 empty（新增模块漏登记会被 ModulePathRegistryTest 拦下）
     */
    public static Optional<String> moduleOf(String path) {
        if (path == null || path.isBlank()) {
            return Optional.empty();
        }
        for (ModuleDef def : MODULES) {
            if (def.menuPaths().contains(path)) {
                return Optional.of(def.code());
            }
        }
        Optional<String> best = Optional.empty();
        int bestLen = -1;
        for (ModuleDef def : MODULES) {
            for (String prefix : def.menuPrefixes()) {
                // 复审 P3-10：段边界匹配——/system 不吞 /system-foo 这类未来路径
                boolean hit = path.equals(prefix) || path.startsWith(prefix + "/");
                if (hit && prefix.length() > bestLen) {
                    best = Optional.of(def.code());
                    bestLen = prefix.length();
                }
            }
        }
        return best;
    }
}
