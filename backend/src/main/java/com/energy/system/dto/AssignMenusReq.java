package com.energy.system.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 给角色分配菜单请求。
 */
@Data
public class AssignMenusReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 菜单ID列表（全量覆盖） */
    @NotNull(message = "菜单列表不能为空")
    private List<Long> menuIds;
}
