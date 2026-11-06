package com.energy.system.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 租户主表（sys_tenant）：客户实体。
 *
 * <p>历史版本无此表——租户仅由 sys_user.tenant_id / tenant_module.tenant_id 隐式派生，
 * 无开通入口、无租户级信息。本表补齐租户主实体：客户开通/客户管理的锚点。</p>
 */
@Data
@TableName("sys_tenant")
public class SysTenant implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（=租户ID，与各业务表 tenant_id 同口径） */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 客户名称 */
    private String name;

    /** 联系人 */
    private String contact;

    /** 联系电话 */
    private String phone;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 逻辑删除 */
    private Integer deleted;

    /** 创建时间 */
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime createTime;

    /** 更新时间 */
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updateTime;
}
