package com.energy.system.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 开通客户请求（客户管理 → 开通向导）。
 *
 * <p>一次性完成：租户主表行 + 租户管理员角色（code=admin，TENANT 作用域）+ 管理员账号 +
 * 免费模块默认开通 + 勾选的付费模块（可选到期日）+ 客户白标。</p>
 */
@Data
public class CreateTenantReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 客户名称 */
    @NotBlank(message = "客户名称不能为空")
    private String name;

    /** 联系人 */
    private String contact;

    /** 联系电话 */
    private String phone;

    /** 管理员登录名 */
    @NotBlank(message = "管理员登录名不能为空")
    private String username;

    /** 管理员昵称（默认取登录名） */
    private String nickname;

    /** 管理员初始密码（BCrypt 落库） */
    @NotBlank(message = "初始密码不能为空")
    @Size(min = 6, message = "初始密码至少 6 位")
    private String password;

    /** 勾选的付费功能模块码（免费模块随租户默认开通，无需传入） */
    private List<String> modules;

    /** 付费模块统一到期日（yyyy-MM-dd；为空=永久开通） */
    private String expiry;

    /** 客户白标（可空；systemName 缺省取客户名称，logoUrl 缺省 /logo.png） */
    private WhiteLabelUpdateReq whiteLabel;
}
