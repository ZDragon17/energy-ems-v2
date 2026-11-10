package com.energy.system.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 角色新增/修改请求。
 */
@Data
public class RoleSaveReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 角色ID（新增不必填） */
    private Long id;

    /** 角色编码 */
    @NotBlank(message = "角色编码不能为空")
    private String code;

    /** 角色名称 */
    @NotBlank(message = "角色名称不能为空")
    private String name;

    /** 备注 */
    private String remark;
}
