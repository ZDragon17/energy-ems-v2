package com.energy.system.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 用户新增/修改请求。修改时 id 必填；不传 password 表示不修改密码。
 */
@Data
public class UserSaveReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 用户ID（新增不必填） */
    private Long id;

    /** 登录名 */
    @NotBlank(message = "用户名不能为空")
    private String username;

    /** 昵称 */
    private String nickname;

    /** 手机号 */
    private String phone;

    /** 邮箱 */
    private String email;

    /** 明文密码（只写不读） */
    private String password;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 角色ID列表 */
    private List<Long> roleIds;

    /** 用户级菜单覆盖：NULL/空 = 继承角色菜单；非空 = 用户自定义可见菜单（仍受租户模块过滤） */
    private List<Long> menuIds;

    /** 租户ID（仅超管可指定；非超管强制为本租户，服务层覆盖） */
    private Long tenantId;
}
