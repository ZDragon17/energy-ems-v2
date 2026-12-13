package com.energy.common.config;

import com.energy.common.security.AccessCodes;
import org.springframework.util.AntPathMatcher;

import java.util.List;
import java.util.Set;

/**
 * API 路径 → 所需租户模块 的声明式规则表（与前端路由 meta.module 对齐）。
 *
 * <p>匹配语义：按声明顺序首条命中生效，命中规则要求租户开通 anyOf 中<b>任一</b>模块；
 * 公共规则（{@link #pub}）命中 = 显式登记的公共接口（登录、设备上报、白标公开读等），
 * 不做模块校验——但<b>仍须显式登记</b>：启动期 {@code ModuleCoverageValidator} 会
 * 校验全部 /api 端点均已命中规则，未登记端点直接启动失败（fail-fast），
 * 杜绝"新增接口忘补规则 → 默认公共放行"的隐式逃逸。</p>
 *
 * <p>为什么用 anyOf 而不是一对一：部分接口被多个模块页面共用（如首页、能耗、大屏都读营收概览；
 * 储能策略页与光储充储能页都用策略下发），一对一会让开通了其中一个模块的租户页面报错。
 * 新增接口时须对照前端调用方补规则；设备读端点依赖服务层 TenantContext.assertSiteVisible
 * 做站点级隔离（读=公共+站点守卫，写=admin 模块）。</p>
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

    /** 显式登记的公共接口：命中即放行（不校验模块），但纳入启动覆盖校验 */
    private static Rule pub(String pattern) {
        return new Rule(pattern, null, null);
    }

    /** 公共读（仅 GET/HEAD 命中，写方法落入后续规则；仍由登录拦截器强制登录态） */
    private static Rule pubRead(String pattern) {
        return new Rule(pattern, true, null);
    }

    /** 顺序敏感：更具体的规则在前 */
    /** 平台管理面模块码（与角色码 admin 同字面不同义，见 AccessCodes）。 */
    private static final String ADMIN = AccessCodes.MODULE_PLATFORM_ADMIN;

    private static final List<Rule> RULES = List.of(
            // 认证（登录/登出/当前用户：Sa-Token 登录拦截器已强制登录态，模块无关）
            pub("/api/auth/login"),
            pub("/api/auth/logout"),
            pub("/api/auth/me"),
            // 个人中心：改密码/更新资料——任何已登录用户可调（服务层 StpUtil 强制登录，
            // 改密码须校验原密码，匿名无会话自然被拒），不绑具体模块
            pub("/api/auth/password"),
            pub("/api/auth/profile"),
            // 虚拟电厂
            any("/api/vpp/**", "vpp"),
            // 企业领域模型（资产拓扑/市场/财务/控制/OTA/数据质量/多能源/AI/外部集成）：
            // 主数据与规则读写随平台管理模块，读端点另有服务层租户/站点守卫
            any("/api/enterprise/**", ADMIN),
            // 光储充：概览/营收/储能/充电桩看板；充电定价也在后台站点管理页配置
            any("/api/dashboard/evcs-*", "evcs"),
            any("/api/dashboard/chargers", "evcs"),
            any("/api/evcs/**", "evcs", ADMIN),
            // OCPP 充电桩配置与远程命令：随光储充模块，控制器另有 admin 角色 + requireSiteVisible 站点守卫
            any("/api/ocpp/**", "evcs", ADMIN),
            // 站点就绪度清单（站点管理页的引导）：随资产积木（asset）与平台管理（admin）
            any("/api/dashboard/site-readiness", "asset", ADMIN),
            any("/api/dashboard/site-readiness/signoffs", "asset", ADMIN),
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
            // 策略下发/回显/离线评估历史：储能策略页与光储充储能管理页共用
            // （/** 含 /api/devices/{id}/strategy 本身；须置于下方设备读公共兜底之前）
            any("/api/devices/strategy", "storage", "evcs"),
            any("/api/devices/*/strategy/**", "storage", "evcs"),
            // 产品物模型：策略面板只读引用，增删改归后台
            read("/api/devices/products/**", ADMIN, "storage", "evcs"),
            write("/api/devices/products/**", ADMIN),
            // 产品目录上游维度（设备类型/厂商品牌，V65）：读=登录选型面（模块无关，
            // 与菜单/白标同层）；写=仅平台管理（controller 另有 SUPER_ADMIN 角色门）
            // ——须置于 write("/api/devices/**") 之前
            pubRead("/api/devices/catalog/types"),
            pubRead("/api/devices/catalog/manufacturers"),
            write("/api/devices/catalog/**", ADMIN),
            // 设备直连上报（API-Key 认证，非用户会话）——必须置于 write("/api/devices/**") 之前
            pub("/api/devices/telemetry"),
            // 设备实例/生命周期：写（创建/更新/删除/命令/报废/资产记录）= 平台代管（admin）+
            // 客户自助（asset，双角色分离：站点/设备是客户自有资产，服务层 assertSiteVisible 隔离）；
            // 读（列表/详情/状态/生命周期查询）为公共——服务层 assertSiteVisible 已做站点级隔离
            write("/api/devices/**", ADMIN, "asset"),
            pub("/api/devices/**"),
            // 设备 API-Key 管理：签发/吊销/轮换（拿明文即可伪造设备上报）——客户自助接入自己设备
            // 与平台代管双归属（asset/admin），服务端签发记录归属
            any("/api/device-auth/devices/**/keys", ADMIN, "asset"),
            any("/api/device-auth/keys/**", ADMIN, "asset"),
            // 设备认证通道（EMQX 回调 / 设备 verify）：非用户会话，公共
            pub("/api/device-auth/verify"),
            pub("/api/device-auth/emqx/**"),
            // 告警记录：首页与大屏展示近期告警，确认/恢复归告警中心
            read("/api/alert/records/**", "alert", "dashboard", "bigscreen"),
            write("/api/alert/records/**", "alert"),
            any("/api/alert/rules/**", "alert"),
            any("/api/alert/silence/**", "alert", ADMIN),
            // 租户级站外通知渠道（webhook）：随告警积木，控制器另有管理员角色门
            any("/api/alert/channels/**", "alert"),
            // ---- 付费模块（premium）：租户须开通对应模块（或 admin 平台模块）才可访问；
            //      写端点另加 @SaCheckRole(admin) 控制角色。授权过期由拦截器按 expires_at 判定 ----
            // 虚拟电表（公式点位）：能耗分析页内的付费卡片
            any("/api/computed-points/**", "compute"),
            // 一次图：设计器/运行态都属付费模块
            any("/api/oneline/**", "oneline"),
            // 能碳报表：付费模块（因子维护另加 admin 角色）
            any("/api/carbon/**", "carbon"),
            // 需量分析：付费模块
            any("/api/demand/**", "demand"),
            // 自定义报表：付费模块（模板写另加 admin 角色）
            any("/api/reports/**", "reports"),
            // 可配置看板：大屏读发布布局、设计器读写归后台
            any("/api/dashboards/**", "bigscreen"),
            // 运维工单：付费模块（告警中心一键转单入口对未开通租户隐藏/403 引导）
            any("/api/work-orders/**", "workorder"),
            // 当前用户可见菜单：每个登录用户启动时都要取，与模块无关（同 /api/auth/me）
            pub("/api/system/users/me/menus"),
            pub("/api/system/users/me/menu-tree"),
            // SSE 实时事件流：登录即连（Sa-Token 拦截），事件按租户/可见站点在服务端过滤，模块无关
            pub("/api/realtime/stream"),
            // 组织管理（客户侧用户/角色自助，服务层按会话租户分流+越权防线）；
            // 平台全视角走 /api/users、/api/system/roles（纯 admin 门，超管专属）
            any("/api/org/**", ADMIN, "asset"),
            // 模块目录（签发/授权页共享）：平台侧专属
            any("/api/licenses/catalog", ADMIN),
            // 模块授权自助视图与激活码激活：租户侧功能模块页查看授权/输入激活码自助开通，
            // 平台侧（admin）代看代操作同样放行；签发/续费/吊销仍归平台侧（角色另加 SUPER_ADMIN）
            read("/api/licenses/status/**", "dashboard", ADMIN),
            any("/api/licenses/activate/**", "dashboard", ADMIN),
            any("/api/licenses/generate", ADMIN),
            any("/api/licenses/grant", ADMIN),
            any("/api/licenses/revoke", ADMIN),
            // 客户管理/租户开通（平台方计费与客户全流程）：平台侧专属
            any("/api/tenants/**", ADMIN),
            // 平台运营概览：平台方专属
            any("/api/platform/**", ADMIN),
            // 后台管理
            any("/api/system/**", ADMIN),
            any("/api/operation-logs/**", ADMIN),
            // 用户-站点绑定：客户自服务（org 域，用户/站点服务层按会话租户分流校验）+ 平台代管双归属；
            // 须置于 /api/users/**（admin 专属）之前——租户侧 UserSites 页（asset 模块）依赖
            any("/api/users/*/sites", ADMIN, "asset"),
            any("/api/users/**", ADMIN),
            any("/api/tariff/**", ADMIN, "asset"),
            // 白标读自身租户配置：GET/HEAD 登录即可读（前端主框架品牌来源，不绑业务模块，
            // 服务端按会话租户返回，无 tenantId 参数不可跨租户读）；写（PUT）继续 admin 平台门
            pubRead("/api/white-label"),
            any("/api/white-label", ADMIN),
            // 白标公开读（匿名登录页加载，固定平台租户，排除在上下文恢复拦截器外）
            pub("/api/white-label/public"),
            // 站点列表被各页选择器共用（公共读，服务层 assertSiteVisible 隔离）；
            // 写 = 平台代管（admin）+ 客户自助（asset，服务层可见性守卫）
            write("/api/sites/**", ADMIN, "asset"),
            pub("/api/sites/**")
    );

    private ModuleAccessRules() {
    }

    /**
     * 查询请求所需模块。
     *
     * @param method HTTP 方法
     * @param path   去掉 context-path 的请求路径
     * @return 命中模块规则的 anyOf 集合；null 表示命中公共规则或未命中（均不校验模块）
     */
    public static Set<String> requiredModules(String method, String path) {
        for (Rule rule : RULES) {
            if (rule.matches(method, path)) {
                return rule.anyOf();
            }
        }
        return null;
    }

    /**
     * 全部规则引用的模块码并集（复审 P2-9 防漂移用：规则表里模块码拼错会在
     * enabled.contains 永假——premium 去兜底后该 API 对全员 403 且无告警；
     * 测试断言本集合 ⊆ ModuleCatalog 注册码，拼错即测试红）。
     */
    public static Set<String> referencedModules() {
        Set<String> out = new java.util.HashSet<>();
        for (Rule rule : RULES) {
            if (rule.anyOf() != null) {
                out.addAll(rule.anyOf());
            }
        }
        return out;
    }

    /**
     * 端点是否已显式归类（命中任一规则，含公共规则）。启动期覆盖校验用。
     *
     * @param method HTTP 方法
     * @param path   去掉 context-path 的请求路径
     * @return true=已归类；false=未登记（启动校验应报错）
     */
    public static boolean isCovered(String method, String path) {
        for (Rule rule : RULES) {
            if (rule.matches(method, path)) {
                return true;
            }
        }
        return false;
    }
}
