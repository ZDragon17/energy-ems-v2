package com.energy.system.controller;

import com.energy.common.result.Result;
import com.energy.system.dto.MenuVO;
import com.energy.system.service.ISysMenuService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 菜单接口：树形查询。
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
}
