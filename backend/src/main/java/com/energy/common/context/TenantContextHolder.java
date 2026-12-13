package com.energy.common.context;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.security.AccessCodes;

import java.util.HashSet;
import java.util.Set;

/**
 * 租户上下文持有器：把登录时算好的 tenantId / visibleSiteIds 存入 Sa-Token 会话，
 * 每个请求由 {@code TenantContextInterceptor} 恢复进 ThreadLocal。
 *
 * <p>为什么放会话而不是每请求查库：可见站点集合只在绑定关系变化时才会变，
 * 登录时算一次即可；会话读取是内存操作，避免每个请求多一次 user_site 查询。</p>
 *
 * <p>会话存储约定（会话实现是 ConcurrentHashMap，不允许 null 值）：
 * 超管（不限站点）不写 SESSION_VISIBLE_SITES 键；读取时缺键仅在会话仍拥有
 * SUPER_ADMIN 角色时返回 null（不限站点）——被降权的旧超管会话缺键返回空集，
 * 不把已撤销的超管特权误当全站，重登后按新绑定集合生效；
 * 普通用户写入实际绑定集合（可为空集=无任何站点权限）。</p>
 */
public final class TenantContextHolder {

    /** 会话 key：租户ID */
    public static final String SESSION_TENANT_ID = "tenantId";
    /** 会话 key：可见站点ID集合 */
    public static final String SESSION_VISIBLE_SITES = "visibleSiteIds";

    private TenantContextHolder() {
    }

    /**
     * 登录成功后写入会话。
     *
     * @param tenantId       租户ID
     * @param visibleSiteIds 可见站点集合；null=超管全部可见（不写键）
     */
    public static void store(Long tenantId, Set<Long> visibleSiteIds) {
        if (tenantId != null) {
            StpUtil.getSession().set(SESSION_TENANT_ID, tenantId);
        }
        if (visibleSiteIds == null) {
            // 超管：删除键，读取时缺键=不限站点
            StpUtil.getSession().delete(SESSION_VISIBLE_SITES);
        } else {
            StpUtil.getSession().set(SESSION_VISIBLE_SITES, visibleSiteIds);
        }
    }

    /**
     * 从会话恢复 ThreadLocal（由拦截器每请求调用，登录线程外也能用）。
     */
    public static void restoreFromSession() {
        TenantContext.setTenantId(getSessionLong(SESSION_TENANT_ID));
        TenantContext.setUserId(StpUtil.getLoginIdAsLong());
        // 判定超管要查角色表，这几次查询本身不能被租户行级插件过滤，先旁路再落定
        TenantContext.setCrossTenant(true);
        TenantContext.setVisibleSiteIds(getSessionSiteIds());
        TenantContext.setCrossTenant(isSuperAdmin());
    }

    /**
     * 读取会话中的可见站点集合。
     *
     * @return null=超管（键不存在）；否则为绑定站点集合
     */
    @SuppressWarnings("unchecked")
    public static Set<Long> getSessionSiteIds() {
        Object v = StpUtil.getSession().get(SESSION_VISIBLE_SITES);
        // 缺键=超管（store 时对 null 不写键）
        if (v == null) {
            return isSuperAdmin() ? null : java.util.Set.of();
        }
        if (v instanceof Set<?> set) {
            return (Set<Long>) set;
        }
        // 反序列化兜底：List<Number> → Set<Long>
        if (v instanceof Iterable<?> it) {
            Set<Long> ids = new HashSet<>();
            for (Object o : it) {
                if (o instanceof Number n) {
                    ids.add(n.longValue());
                }
            }
            return ids;
        }
        // 会话值损坏/类型不符：fail-closed 返回空集（全拒，重登自愈），null 会被下游
        return java.util.Set.of();
    }

    /**
     * 读会话 Long 值（Sa-Token 存 Integer/Long 均可）。
     */
    private static Long getSessionLong(String key) {
        Object v = StpUtil.getSession().get(key);
        if (v instanceof Number n) {
            return n.longValue();
        }
        return null;
    }

    /**
     * 当前会话是否平台超管（SUPER_ADMIN 角色）。
     *
     * <p>双角色后台分离的判定锚点（admin 积木 = 平台管理面，客户租户不可见）：
     * 非超管时菜单裁剪/modules 快照/模块拦截器三层一致剔除 admin 积木。
     * 无会话或非 web 线程按 false 处理（fail-closed：宁严勿漏）。</p>
     */
    public static boolean isSuperAdmin() {
        try {
            return StpUtil.hasRole("SUPER_ADMIN");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 当前会话是否租户管理员（admin 角色码）。
     *
     * <p>组织管理面（/org/*）的判定锚点：admin 角色 = 租户管理员，可管理本租户用户与私有角色；
     * 普通用户（无 admin 角色）不可见组织管理菜单（所见即所得，与平台面剔除同构）。
     * 超管天然满足（SUPER_ADMIN 角色绑定全量菜单，admin 门对其不生效）。</p>
     */
    public static boolean isAdmin() {
        try {
            return StpUtil.hasRole(AccessCodes.ROLE_TENANT_ADMIN);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 当前会话是否按租户隔离（非超管=true）。
     * 用户/角色各自管理的数据面开关：隔离侧只读/写本租户数据，
     * 全局数据（平台角色、平台账号）不可触达。
     */
    public static boolean isTenantScoped() {
        return !isSuperAdmin();
    }
}
