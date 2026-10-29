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
 * 操作日志（sys_operation_log）。
 */
@Data
@TableName("sys_operation_log")
public class SysOperationLog implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 操作人ID */
    private Long userId;

    /** 操作人登录名 */
    private String username;

    /** 业务模块 */
    private String module;

    /** 动作描述 */
    private String action;

    /** 方法签名，如 com.energy.XxxController.list */
    private String method;

    /** 入参快照（敏感字段已脱敏） */
    private String params;

    /** 来源IP */
    private String ip;

    /** 耗时（毫秒） */
    private Long costMs;

    /** 创建时间 */
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER)
    private LocalDateTime createTime;
}
