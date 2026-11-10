package com.energy.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 菜单实体（sys_menu）：M目录 C菜单 F按钮。
 */
@Data
@TableName("sys_menu")
public class SysMenu implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 父菜单ID，0为根 */
    private Long parentId;

    /** 菜单名称 */
    private String name;

    /** 类型：M目录 C菜单 F按钮 */
    private String type;

    /** 路由路径 */
    private String path;

    /** 前端组件 */
    private String component;

    /** 权限标识，如 system:user:list */
    private String perm;

    /** 图标 */
    private String icon;

    /** 排序，越小越靠前 */
    private Integer sort;
}
