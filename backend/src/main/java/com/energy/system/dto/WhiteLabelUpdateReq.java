package com.energy.system.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 修改白标配置请求。
 */
@Data
public class WhiteLabelUpdateReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 系统名称 */
    @NotBlank(message = "系统名称不能为空")
    private String systemName;

    /** Logo地址 */
    private String logoUrl;

    /** 登录页背景图地址 */
    private String loginBgUrl;

    /** Favicon地址 */
    private String faviconUrl;
}
