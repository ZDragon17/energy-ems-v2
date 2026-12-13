package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 客户（租户）列表行：租户主表信息 + 运营摘要（站点数/模块数/管理员/白标名）。
 */
@Data
public class TenantVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 租户ID */
    private Long id;

    /** 客户名称 */
    private String name;

    /** 联系人 */
    private String contact;

    /** 联系电话 */
    private String phone;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 站点数 */
    private Long siteCount;

    /** 已开通模块数 */
    private Long moduleCount;

    /** 租户管理员登录名（绑定 code=admin 角色）；无则为 null */
    private String adminUsername;

    /** 客户白标系统名；无则为 null */
    private String whiteLabelName;
}
