package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;
import java.util.Set;

/**
 * 登录返回：token + 用户基本信息 + 权限码集合。
 */
@Data
public class LoginVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** Sa-Token 令牌 */
    private String token;

    /** 用户基本信息 */
    private CurrentUserVO user;

    /** 权限码集合（如 system:user:list） */
    private Set<String> permissions;

    /** 用户角色码（如 SUPER_ADMIN），前端据此渲染管理入口 */
    private List<String> roles;

    /** 开通的功能模块列表（白标裁剪用） */
    private List<String> modules;
}
