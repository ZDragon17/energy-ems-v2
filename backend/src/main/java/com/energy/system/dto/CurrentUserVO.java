package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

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
}
