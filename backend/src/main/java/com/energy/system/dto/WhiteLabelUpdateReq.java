package com.energy.system.dto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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

    /** 系统名称（列宽 VARCHAR(128)，超长由 R162 @Size 在校验层拦截，不再下传撞 DB） */
    @NotBlank(message = "系统名称不能为空")
    @Size(max = 128, message = "系统名称不能超过 128 字符")
    private String systemName;

    /**
     * 品牌图地址：http(s) 绝对地址或站内 / 相对路径；空串/null 表示清除（R111，
     * 与前端 Tenants.vue BRAND_URL_RE 口径一致——此前垃圾值原样入库被 img/favicon 引用）
     */
    @Pattern(regexp = "^(https?://\\S+|/\\S+)?$", message = "Logo 须为 http(s) 地址或站内 / 开头路径")
    private String logoUrl;

    @Pattern(regexp = "^(https?://\\S+|/\\S+)?$", message = "登录页背景图须为 http(s) 地址或站内 / 开头路径")
    private String loginBgUrl;

    @Pattern(regexp = "^(https?://\\S+|/\\S+)?$", message = "Favicon 须为 http(s) 地址或站内 / 开头路径")
    private String faviconUrl;
}
