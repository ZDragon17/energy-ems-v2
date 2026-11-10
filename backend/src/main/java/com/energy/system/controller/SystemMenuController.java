package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.dto.MenuVO;
import com.energy.system.entity.SysMenu;
import com.energy.system.service.ISysMenuService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 菜单接口：树形查询（SUPER_ADMIN | admin）+ 平台侧菜单维护（仅 SUPER_ADMIN）。
 */
@RestController
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequestMapping("/api/system/menus")
public class SystemMenuController {

    private final ISysMenuService menuService;

    /**
     * 构造注入菜单服务。
     *
     * @param menuService 菜单服务
     */
    public SystemMenuController(ISysMenuService menuService) {
        this.menuService = menuService;
    }

    /**
     * 查询全量菜单树。
     *
     * @return 菜单树
     */
    @GetMapping
    public Result<List<MenuVO>> tree() {
        return Result.success(menuService.tree());
    }

    /**
     * 新增菜单（平台侧菜单管理；C 菜单路径须已登记功能模块）。
     *
     * @param menu 菜单
     * @return 新建节点
     */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping
    public Result<MenuVO> create(@RequestBody SysMenu menu) {
        return Result.success(menuService.create(menu));
    }

    /**
     * 更新菜单（平台侧菜单管理，null 字段不更新）。
     *
     * @param id   菜单 ID
     * @param menu 菜单
     * @return 更新后节点
     */
    @SaCheckRole("SUPER_ADMIN")
    @PutMapping("/{id}")
    public Result<MenuVO> update(@PathVariable Long id, @RequestBody SysMenu menu) {
        menu.setId(id);
        return Result.success(menuService.update(menu));
    }

    /**
     * 删除菜单（平台侧菜单管理；有子菜单拒绝，先清角色-菜单关联再物理删）。
     *
     * @param id 菜单 ID
     * @return 无数据
     */
    @SaCheckRole("SUPER_ADMIN")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        menuService.deleteMenu(id);
        return Result.success();
    }
}
