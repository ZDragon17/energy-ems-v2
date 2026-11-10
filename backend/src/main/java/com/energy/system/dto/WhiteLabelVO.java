package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 白标配置视图（公开接口也返回）。
 */
@Data
public class WhiteLabelVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 系统名称 */
    private String systemName;

    /** Logo地址 */
    private String logoUrl;

    /** 登录页背景图地址 */
    private String loginBgUrl;

    /** Favicon地址 */
    private String faviconUrl;
}
