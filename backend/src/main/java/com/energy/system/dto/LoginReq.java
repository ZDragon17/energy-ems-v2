package com.energy.system.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 登录请求。
 */
@Data
public class LoginReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 登录名 */
    @NotBlank(message = "用户名不能为空")
    private String username;

    /** 明文密码（仅本次传输，落库为 BCrypt） */
    @NotBlank(message = "密码不能为空")
    private String password;
}
