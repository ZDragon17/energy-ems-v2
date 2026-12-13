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
 * 系统用户实体（sys_user）。
 */
@Data
@TableName("sys_user")
public class SysUser implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 登录名（唯一） */
    private String username;

    /** 密码（BCrypt 密文，只写不读） */
    private String password;

    /** 昵称 */
    private String nickname;

    /** 手机号 */
    private String phone;

    /** 邮箱 */
    private String email;

    /** 用户级菜单覆盖：逗号分隔菜单ID；NULL/空=继承角色菜单（与模块授权联动，见 V54） */
    private String menuIds;

    /** 是否已改密：false=首登/被重置后待改密（登录响应回传 mustChangePassword），true=已改密（V55） */
    private Boolean passwordChanged;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 逻辑删除：0未删 1已删 */
    private Integer deleted;

    /** 创建时间（DB 默认值） */
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime createTime;

    /** 更新时间（DB 默认值，由触发器/应用外维护） */
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updateTime;
}
