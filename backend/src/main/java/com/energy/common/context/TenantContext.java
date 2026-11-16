package com.energy.common.context;

import java.util.Set;

/**
 * 租户与站点上下文（ThreadLocal）。
 *
 * <p>多租户：租户ID、用户ID、可见站点集合由 TenantContextInterceptor 在每个请求开始时
 * 从 Sa-Token 会话恢复，请求结束清理。各模块查询业务数据时必须通过 TenantContext
 * 做站点级数据隔离，禁止跨模块直接读表。</p>
 */
public final class TenantContext {

    private static final ThreadLocal<Long> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<Set<Long>> SITE_IDS = new ThreadLocal<>();
    private static final ThreadLocal<Long> CURRENT_USER = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> CROSS_TENANT = new ThreadLocal<>();

    private TenantContext() {
    }

    /**
     * 设置租户ID。
     *
     * @param tenantId 租户ID
     */
    public static void setTenantId(Long tenantId) {
        TENANT.set(tenantId);
    }

    /**
     * 获取租户ID。
     *
     * @return 租户ID
     */
    public static Long getTenantId() {
        return TENANT.get();
    }

    /**
     * 设置当前用户可见的站点ID集合。
     *
     * @param siteIds 站点ID集合
     */
    public static void setVisibleSiteIds(Set<Long> siteIds) {
        SITE_IDS.set(siteIds);
    }

    /**
     * 获取可见站点ID集合。
     *
     * @return 站点ID集合，可能为 null（表示未设置/超管）
     */
    public static Set<Long> getVisibleSiteIds() {
        return SITE_IDS.get();
    }

    /**
     * 设置当前用户ID。
     *
     * @param userId 用户ID
     */
    public static void setUserId(Long userId) {
        CURRENT_USER.set(userId);
    }

    /**
     * 获取当前用户ID。
     *
     * @return 用户ID
     */
    public static Long getUserId() {
        return CURRENT_USER.get();
    }

    /**
     * 标记当前请求是否可跨租户（平台超管）。
     * 由 restoreFromSession 一次性算好，避免租户插件每条 SQL 都查会话角色。
     *
     * @param crossTenant true=不受租户行级过滤
     */
    public static void setCrossTenant(boolean crossTenant) {
        CROSS_TENANT.set(crossTenant);
    }

    /**
     * 当前请求是否可跨租户。
     *
     * @return true=平台超管
     */
    public static boolean isCrossTenant() {
        return Boolean.TRUE.equals(CROSS_TENANT.get());
    }

    /** 清理线程上下文。 */
    public static void clear() {
        TENANT.remove();
        SITE_IDS.remove();
        CURRENT_USER.remove();
        CROSS_TENANT.remove();
    }

    /**
     * 站点访问守卫：校验当前用户是否可访问指定站点，不可访问则抛 403 业务异常。
     *
     * <p>所有按 siteId 查询/写入的业务接口必须先过此守卫，防止越权读取他人站点数据
     * （前端路由 roles 仅是 UX，不构成安全边界）。</p>
     *
     * @param siteId 业务站点ID；null 直接放行由参数校验兜底
     */
    public static void assertSiteVisible(Long siteId) {
        if (siteId == null) {
            return;
        }
        // siteId=0 表示全局默认（如全局电价方案/全局规则），不绑定具体站点，所有租户可见
        if (siteId == 0L) {
            return;
        }
        Set<Long> visible = SITE_IDS.get();
        // null=超管（不限站点）；非空集合须包含目标站点
        if (visible != null && !visible.contains(siteId)) {
            throw new SecurityException("无权访问站点: " + siteId);
        }
    }
}
