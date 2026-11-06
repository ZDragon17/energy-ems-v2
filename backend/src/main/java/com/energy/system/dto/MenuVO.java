package com.energy.system.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 菜单树形节点。
 */
@Data
public class MenuVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 菜单ID */
    private Long id;

    /** 父菜单ID */
    private Long parentId;

    /** 菜单名称 */
    private String name;

    /** 类型：M目录 C菜单 F按钮 */
    private String type;

    /** 路由路径 */
    private String path;

    /** 前端组件 */
    private String component;

    /** 权限标识 */
    private String perm;

    /** 图标 */
    private String icon;

    /** 排序 */
    private Integer sort;

    /** 授权过期锁定：模块曾开通但已过期——菜单保留显示、前端上锁（锁图标+不可点击）。 */
    private Boolean locked;

    /** 子节点 */
    private List<MenuVO> children = new ArrayList<>();
}
