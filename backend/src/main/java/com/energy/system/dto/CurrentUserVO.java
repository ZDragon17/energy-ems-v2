package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 当前登录用户基本信息（不含密码，手机号已脱敏）。
 */
@Data
public class CurrentUserVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 用户ID */
    private Long id;

    /** 登录名 */
    private String username;

    /** 昵称 */
    private String nickname;

    /** 手机号（脱敏） */
    private String phone;

    /** 邮箱 */
    private String email;

    /** 租户ID */
    private Long tenantId;

    /** 用户角色码（如 SUPER_ADMIN/admin），会话恢复时供前端重建权限快照 */
    private List<String> roles;

    /** 租户开通的功能模块列表（白标裁剪），会话恢复时供前端重建模块快照 */
    private List<String> modules;

    /** 是否需要强制修改密码（首次登录/管理员重置密码后，前端引导改密） */
    private Boolean mustChangePassword;

    /**
     * 当前用户可见站点 ID 集合（null=超管全量；空集=未绑定任何站点）。
     * 前端据此区分「无数据」与「无站点权限」，空集时列表页给绑定引导而非误导性的「暂无数据」。
     */
    private List<Long> visibleSiteIds;
}
