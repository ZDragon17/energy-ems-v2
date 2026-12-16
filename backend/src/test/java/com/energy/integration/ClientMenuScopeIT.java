package com.energy.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 双角色后台分离（整体复核后落地）：
 * admin 积木 = 平台管理面（系统管理组 + 平台概览），客户租户用户三层不可见——
 * modules 快照不含 admin、菜单树无平台侧路径、API 触达平台接口业务码 403；
 * 超管不受影响（平台+业务全量）。登录分流：超管落 /platform，客户落业务首页。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ClientMenuScopeIT extends AbstractIT {

    /** demo_ops（V4 种子，租户 1 成员、无角色绑定）= 客户租户普通用户样本 */
    private String opsToken;

    private String opsToken() {
        if (opsToken == null) {
            opsToken = login("demo_ops", "admin123");
        }
        return opsToken;
    }

    private String login(String username, String password) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), headers), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        return String.valueOf(data.get("token"));
    }

    private List<String> modules(String token) {
        ResponseEntity<Map> res = restTemplate.exchange("/api/auth/me", HttpMethod.GET,
                new HttpEntity<Void>(authHeader(token)), Map.class);
        Map body = res.getBody();
        return (List<String>) ((Map) body.get("data")).get("modules");
    }

    private List<String> menuPaths(String token) {
        ResponseEntity<Map> res = restTemplate.exchange("/api/system/users/me/menus", HttpMethod.GET,
                new HttpEntity<Void>(authHeader(token)), Map.class);
        Map body = res.getBody();
        return (List<String>) body.get("data");
    }

    private List<Map> menuTree(String token) {
        ResponseEntity<Map> res = restTemplate.exchange("/api/system/users/me/menu-tree", HttpMethod.GET,
                new HttpEntity<Void>(authHeader(token)), Map.class);
        Map body = res.getBody();
        return (List<Map>) body.get("data");
    }

    private HttpHeaders authHeader(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        return h;
    }

    @Test
    @DisplayName("客户用户 modules 快照不含 admin 积木（平台管理面不下发）")
    void clientModulesExcludeAdmin() {
        List<String> mods = modules(opsToken());
        assertFalse(mods.contains("admin"), "客户用户 modules 不应含 admin: " + mods);
        assertTrue(mods.contains("dashboard"), "业务积木正常下发");
    }

    @Test
    @DisplayName("客户用户菜单树不含平台侧路径（/admin/*、/system/*、/platform），业务路径齐全")
    void clientMenuExcludesPlatformSide() {
        List<String> paths = menuPaths(opsToken());
        assertFalse(paths.contains("/platform"), "平台概览不下发");
        assertTrue(paths.stream().noneMatch(p -> p.startsWith("/admin/")),
                "系统管理组路径不下发: " + paths);
        assertTrue(paths.stream().noneMatch(p -> p.startsWith("/system/")),
                "系统设置路径不下发: " + paths);
        assertTrue(paths.contains("/dashboard"), "业务首页可见");
        assertTrue(paths.contains("/alert/center"), "告警中心可见");
        assertTrue(paths.contains("/asset/sites"), "站点管理（资产自助）下发给客户");
        assertTrue(paths.contains("/asset/devices"), "设备管理（资产自助）下发给客户");
        assertTrue(paths.stream().noneMatch(p -> p.startsWith("/org/")),
                "组织管理面不下发给普通用户（所见即所得）: " + paths);
        assertFalse(paths.contains("/compute/points"),
                "虚拟电表配置页（admin 专属）不下发给普通用户: " + paths);
    }

    @Test
    @DisplayName("客户用户直调平台接口 → 业务码 403（文案可能来自 @SaCheckRole 或 admin 门）")
    void clientApiBlockedOnPlatformSide() {
        ResponseEntity<Map> res = restTemplate.exchange("/api/system/users", HttpMethod.GET,
                new HttpEntity<Void>(authHeader(opsToken())), Map.class);
        Map body = res.getBody();
        Object code = body.get("code");
        assertTrue("403".equals(String.valueOf(code)) || Integer.valueOf(403).equals(code),
                "平台接口应业务码 403: " + body);
    }

    @Test
    @DisplayName("客户用户仍可读公共业务接口（站点列表/告警记录）")
    void clientKeepsBusinessReads() {
        ResponseEntity<Map> sites = restTemplate.exchange("/api/sites", HttpMethod.GET,
                new HttpEntity<Void>(authHeader(opsToken())), Map.class);
        assertTrue(sites.getStatusCode().is2xxSuccessful(), "站点公共读不受 admin 门影响");
    }

    @Test
    @DisplayName("超管不受 admin 门影响：modules 含 admin、平台面可达、用户/角色自服务入口在位")
    void superAdminUnaffected() {
        String token = login("admin", "admin123");
        // V58：租户 1 补种 admin 模块（ModuleCatalog 声明「FREE 随租户种子预置」但种子遗漏，
        // 模块天花板曾把 /system/*、/platform 整块滤掉）
        assertTrue(modules(token).contains("admin"));
        // 平台面：/platform（V40）+ 系统管理前缀路径随 admin 模块恢复
        assertTrue(menuPaths(token).contains("/platform"), "超管含平台概览（V58 补种 admin 模块后）");
        // V50 收口：/system/roles 等平台侧旧入口已摘除，用户/角色管理收敛到 /org/*（asset）；
        // 超管扁平路径保留 org 入口（菜单树隐藏、URL 直访可达）
        assertFalse(menuPaths(token).contains("/system/roles"), "平台侧旧角色入口已随 V50 摘除");
        assertTrue(menuPaths(token).contains("/org/users"), "用户管理入口（V50 收口后 = /org/users）");
        assertTrue(menuPaths(token).contains("/org/roles"), "角色管理入口（V50 收口后 = /org/roles）");
        assertTrue(menuPaths(token).contains("/compute/points"), "超管含虚拟电表配置页");
        // 扁平路径保留业务首页（守卫放行：平台概览 → 租户 → 站点 下钻可达）。
        // 注：扁平路径仍受超管自身租户（admin 属租户1）的模块天花板约束，
        // 未开通模块（如工商储）不进路径集——下钻入口核心为 /dashboard。
        assertTrue(menuPaths(token).contains("/dashboard"), "超管扁平路径保留业务首页（下钻可达）");
    }

    @Test
    @DisplayName("超管菜单树保留业务任务分组（下钻租户业务时侧栏有入口），仅剔除组织管理与首页概览")
    void superAdminMenuTreeKeepsBusinessGroupsPrunesOrg() {
        List<Map> tree = menuTree(login("admin", "admin123"));
        List<String> rootNames = tree.stream().map(n -> String.valueOf(n.get("name"))).toList();
        assertTrue(rootNames.contains("首页"), "平台概览所在首页目录保留: " + rootNames);
        assertTrue(rootNames.contains("系统管理"), "平台配置面保留: " + rootNames);
        assertTrue(rootNames.contains("站点与设备"), "业务任务分组保留（V102 重构，超管下钻可达）: " + rootNames);
        assertTrue(rootNames.contains("运行监控"), "业务任务分组保留（V102 重构，超管下钻可达）: " + rootNames);
        assertTrue(rootNames.contains("收益与账单"), "业务任务分组保留（V102 重构，超管下钻可达）: " + rootNames);
        // 仅剔除对平台侧无意义的两个入口，且必须连子树一并剔除（不留孤儿根节点）
        assertFalse(rootNames.contains("组织管理"), "组织管理为租户侧组织自助入口，超管菜单不下发: " + rootNames);
        assertFalse(rootNames.contains("首页概览"), "首页概览（租户业务首页）不下发，走平台概览下钻: " + rootNames);
        for (Map<String, Object> root : tree) {
            assertTrue(((List<?>) root.get("children")).stream()
                            .noneMatch(n -> "/org-group".equals(((Map<?, ?>) n).get("path"))),
                    "被剔除目录不得留下孤儿节点: " + root.get("name"));
        }
        Map home = tree.stream().filter(n -> "首页".equals(n.get("name"))).findFirst().orElseThrow();
        List<Map> homeChildren = (List<Map>) home.get("children");
        List<String> childNames = homeChildren.stream().map(n -> String.valueOf(n.get("name"))).toList();
        assertTrue(childNames.contains("平台概览"), "首页目录下保留平台概览: " + childNames);
        assertFalse(childNames.contains("首页概览"), "首页概览（租户站点页）不下发菜单，走平台概览下钻: " + childNames);
    }
}
