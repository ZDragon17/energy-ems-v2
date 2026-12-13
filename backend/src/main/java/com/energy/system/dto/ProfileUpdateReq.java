package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 更新个人信息请求（个人中心；字段可空，null 不更新）。
 */
@Data
public class ProfileUpdateReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 昵称 */
    private String nickname;

    /** 手机号 */
    private String phone;

    /** 邮箱 */
    private String email;
}
