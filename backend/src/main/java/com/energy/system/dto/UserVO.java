package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 用户视图对象：不含密码，手机号已脱敏。
 */
@Data
public class UserVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 用户ID */
    private Long id;

    /** 登录名 */
    private String username;

    /** 昵称 */
    private String nickname;

    /** 手机号（脱敏，如 138****1234） */
    private String phone;

    /** 邮箱 */
    private String email;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 租户ID */
    private Long tenantId;

    /** 角色ID列表 */
    private List<Long> roleIds;

    /** 创建时间 */
    private LocalDateTime createTime;
}
