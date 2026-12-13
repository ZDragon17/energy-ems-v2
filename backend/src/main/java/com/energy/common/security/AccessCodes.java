package com.energy.common.security;

/**
 * 权限相关的字面码。"admin" 在系统里有两个互不相干的含义，字面相同、已落库，不能改值，
 * 所以在代码里用不同常量名区分，避免读代码时把"模块门"和"角色门"混为一谈。
 */
public final class AccessCodes {

    /** 模块码（tenant_module.module_code）：平台管理面积木，仅平台方可用，客户租户不可开通。 */
    public static final String MODULE_PLATFORM_ADMIN = "admin";

    /** 角色码：租户管理员，可管本租户用户与私有角色。与 {@link #MODULE_PLATFORM_ADMIN} 无关。 */
    public static final String ROLE_TENANT_ADMIN = "admin";

    /** 角色码：平台超管。 */
    public static final String ROLE_SUPER_ADMIN = "SUPER_ADMIN";

    private AccessCodes() {
    }
}
