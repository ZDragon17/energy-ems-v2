package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 角色视图对象。
 */
@Data
public class RoleVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 角色ID */
    private Long id;

    /** 角色编码 */
    private String code;

    /** 角色名称 */
    private String name;

    /** 备注 */
    private String remark;

    /** 所属租户ID（平台全视角区分归属；PLATFORM 全局角色显示平台） */
    private Long tenantId;

    /** 所属租户名称（平台全视角列表展示用） */
    private String tenantName;

    /** 创建时间 */
    private LocalDateTime createTime;
}
