package com.energy.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 租户功能模块（白标裁剪）。
 */
@Data
@TableName("tenant_module")
public class TenantModule implements Serializable {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 模块编码：storage/evcs/vpp/bigscreen/admin */
    private String moduleCode;

    /** 模块名称 */
    private String moduleName;

    /** 是否启用：1启用 0停用 */
    private Integer enabled;

    /** 排序 */
    private Integer sort;

    /** 付费积木授权有效期（NULL=免费/永久）；过期视为未开通 */
    private LocalDateTime expiresAt;

    /** 创建时间 */
    private LocalDateTime createTime;
}
