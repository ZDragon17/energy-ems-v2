package com.energy.common.context;

import cn.dev33.satoken.stp.StpUtil;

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
 * 超管（不限站点）不写 SESSION_VISIBLE_SITES 键，读取时缺键即视为超管；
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
        TenantContext.setVisibleSiteIds(getSessionSiteIds());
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
            return null;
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
        return null;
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
}
