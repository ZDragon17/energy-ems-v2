package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import jakarta.validation.Valid;
import com.energy.system.dto.RoleSaveReq;
import com.energy.system.dto.RoleVO;
import com.energy.system.service.ISysRoleService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 租户角色管理（组织管理，客户侧入口）：与平台侧 /api/system/roles（超管全视角）
 * 共用 {@link ISysRoleService}，服务层按会话分流——非超管只见/只动本租户私有角色，
 * 全局角色（SUPER_ADMIN）只读不可改删，保留角色码不可占用。
 */
@RestController
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequestMapping("/api/org/roles")
public class OrgRoleController {

    private final ISysRoleService roleService;

    public OrgRoleController(ISysRoleService roleService) {
        this.roleService = roleService;
    }

    /** 分页查询本租户角色（租户视角恒含本租户全部角色：内置 admin 锚点 + 自建）。 */
    @GetMapping
    public Result<Page<RoleVO>> page(@RequestParam(defaultValue = "1") int pageNum,
                                     @RequestParam(defaultValue = "10") int pageSize,
                                     @RequestParam(required = false) String name) {
        return Result.success(roleService.pageRoles(pageNum, pageSize, name, true));
    }

    /** 新建本租户角色（租户归属由服务层强制）。 */
    @OpLog(module = "组织管理", action = "新建角色")
    @PostMapping
    public Result<Void> create(@Valid @RequestBody RoleSaveReq req) {
        roleService.saveRole(req);
        return Result.success();
    }

    /**
     * 更新本租户角色。
     *
     * <p>刻意不加 @Valid：与 OrgUserController.update 同理——服务层
     * assertRoleMutable（跨租户/平台角色 404 防探测）须先于参数校验执行，
     * 避免校验先于鉴权泄露信息。</p>
     */
    @OpLog(module = "组织管理", action = "更新角色")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody RoleSaveReq req) {
        req.setId(id);
        roleService.saveRole(req);
        return Result.success();
    }

    /** 删除本租户角色。 */
    @OpLog(module = "组织管理", action = "删除角色")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        roleService.deleteRole(id);
        return Result.success();
    }

    /** 分配本租户角色的菜单。 */
    @OpLog(module = "组织管理", action = "分配角色菜单")
    @PostMapping("/{id}/menus")
    public Result<Void> assignMenus(@PathVariable Long id, @Valid @RequestBody com.energy.system.dto.AssignMenusReq req) {
        roleService.assignMenus(id, req.getMenuIds());
        return Result.success();
    }

    /** 角色的菜单 ID 集合。 */
    @GetMapping("/{id}/menus")
    public Result<List<Long>> menuIds(@PathVariable Long id) {
        return Result.success(roleService.getMenuIds(id));
    }
}
