package com.energy.common.config;

import org.springframework.util.AntPathMatcher;

import java.util.List;
import java.util.Set;

/**
 * API 路径 → 所需租户模块 的声明式规则表（与前端路由 meta.module 对齐）。
 *
 * <p>匹配语义：按声明顺序首条命中生效，命中规则要求租户开通 anyOf 中<b>任一</b>模块；
 * 无规则命中 = 公共接口（登录、站点/设备读、白标公开等），不做模块校验。</p>
 *
 * <p>为什么用 anyOf 而不是一对一：部分接口被多个模块页面共用（如首页、能耗、大屏都读营收概览；
 * 储能策略页与光储充储能页都用策略下发），一对一会让开通了其中一个模块的租户页面报错。
 * 新增接口时须对照前端调用方补规则，否则默认公共放行。</p>
 */
public final class ModuleAccessRules {

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    /** 单条规则：readOnly 为 null 不限方法；true 只匹配读（GET/HEAD）；false 只匹配写 */
    private record Rule(String pattern, Boolean readOnly, Set<String> anyOf) {
        boolean matches(String method, String path) {
            boolean isRead = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
            if (readOnly != null && readOnly != isRead) {
                return false;
            }
            return MATCHER.match(pattern, path);
        }
    }

    private static Rule any(String pattern, String... modules) {
        return new Rule(pattern, null, Set.of(modules));
    }

    private static Rule read(String pattern, String... modules) {
        return new Rule(pattern, true, Set.of(modules));
    }

    private static Rule write(String pattern, String... modules) {
        return new Rule(pattern, false, Set.of(modules));
    }

    /** 顺序敏感：更具体的规则在前 */
    private static final List<Rule> RULES = List.of(
            // 虚拟电厂
            any("/api/vpp/**", "vpp"),
            // 光储充：概览/营收/储能/充电桩看板；充电定价也在后台站点管理页配置
            any("/api/dashboard/evcs-*", "evcs"),
            any("/api/dashboard/chargers", "evcs"),
            any("/api/evcs/**", "evcs", "admin"),
            // 能耗 / 收益 / 大屏 专属看板
            any("/api/dashboard/energy-ranking", "energy"),
            any("/api/dashboard/revenue-monthly", "revenue"),
            any("/api/dashboard/site-revenue-ranking", "bigscreen"),
            // 营收概览三件套被首页、能耗、收益、大屏共用
            any("/api/revenue/overview", "dashboard", "energy", "revenue", "bigscreen"),
            any("/api/revenue/power-curve", "dashboard", "energy", "revenue", "bigscreen"),
            any("/api/revenue/energy-composition", "dashboard", "energy", "revenue", "bigscreen"),
            any("/api/revenue/**", "revenue"),
            any("/api/billing/**", "revenue"),
            // 预测/调度建议：调度建议在储能策略页，光伏预测在能耗分析页
            any("/api/ai/dispatch/**", "storage"),
            any("/api/ai/pv-forecast", "energy"),
            any("/api/ai/load-forecast", "storage", "energy"),
            // 回测准确率随负荷预测展示（能耗页）；运营诊断卡片在储能策略页
            any("/api/ai/forecast/**", "storage", "energy"),
            any("/api/ai/insight", "storage"),
            // 策略下发/回显：储能策略页与光储充储能管理页共用
            any("/api/devices/strategy", "storage", "evcs"),
            any("/api/devices/*/strategy", "storage", "evcs"),
            // 产品物模型：策略面板只读引用，增删改归后台
            read("/api/devices/products/**", "admin", "storage", "evcs"),
            write("/api/devices/products/**", "admin"),
            // 告警记录：首页与大屏展示近期告警，确认/恢复归告警中心
            read("/api/alert/records/**", "alert", "dashboard", "bigscreen"),
            write("/api/alert/records/**", "alert"),
            any("/api/alert/rules/**", "admin"),
            any("/api/alert/silence/**", "admin"),
            // 后台管理
            any("/api/system/**", "admin"),
            any("/api/operation-logs/**", "admin"),
            any("/api/users/**", "admin"),
            any("/api/tariff/**", "admin"),
            any("/api/white-label", "admin"),
            // 站点列表被各页选择器共用（公共读），增删改归后台
            write("/api/sites/**", "admin")
    );

    private ModuleAccessRules() {
    }

    /**
     * 查询请求所需模块。
     *
     * @param method HTTP 方法
     * @param path   去掉 context-path 的请求路径
     * @return 命中规则的 anyOf 模块集合；null 表示公共接口不校验
     */
    public static Set<String> requiredModules(String method, String path) {
        for (Rule rule : RULES) {
            if (rule.matches(method, path)) {
                return rule.anyOf();
            }
        }
        return null;
    }
}
