package com.energy.system.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.common.result.Result;
import com.energy.system.dto.MenuVO;
import com.energy.system.service.ISysMenuService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 当前用户的菜单可见性接口。
 *
 * <p>独立控制器而非挂在 SystemMenuController 下：后者类级 @SaCheckRole 限管理员，
 * 而「我的菜单」是所有登录用户的首屏依赖（前端导航与路由守卫消费）。</p>
 */
@RestController
@RequestMapping("/api/system/users/me")
public class MeMenuController {

    private final ISysMenuService menuService;

    public MeMenuController(ISysMenuService menuService) {
        this.menuService = menuService;
    }

    /**
     * 当前用户可见的菜单页路径（租户模块 ∩ 角色菜单，空分配继承租户全量）。
     *
     * @return 路径列表（如 /dashboard、/vpp/settlement）
     */
    @GetMapping("/menus")
    public Result<List<String>> myMenus() {
        Long userId = StpUtil.getLoginIdAsLong();
        Long tenantId = TenantContext.getTenantId();
        return Result.success(menuService.visibleMenuPaths(userId, tenantId));
    }

    /**
     * 当前用户可见菜单树（M/C 两级，租户模块 ∩ 角色菜单）：前端侧边栏渲染来源；
     * 扁平路径见 {@link #myMenus()}（路由守卫继续用它做无状态校验）。
     *
     * @return 剪枝后的菜单树
     */
    @GetMapping("/menu-tree")
    public Result<List<MenuVO>> myMenuTree() {
        Long userId = StpUtil.getLoginIdAsLong();
        Long tenantId = TenantContext.getTenantId();
        return Result.success(menuService.visibleMenuTree(userId, tenantId));
    }
}
