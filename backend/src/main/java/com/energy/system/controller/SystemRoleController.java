package com.energy.system.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.system.dto.AssignMenusReq;
import com.energy.system.dto.RoleSaveReq;
import com.energy.system.dto.RoleVO;
import com.energy.system.service.ISysRoleService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 角色管理接口：CRUD + 分配菜单。
 *
 * <p>写操作仅 SUPER_ADMIN：租户 admin 可经「创建角色 + 分配菜单」自授 SUPER_ADMIN，
 * 角色管理是提权面，写权限不能下放（复审 P2-3）；只读（角色列表/已分配菜单）
 * 放宽到 SUPER_ADMIN 或 admin，供租户管理员查看角色配置。</p>
 */
@RestController
@RequestMapping("/api/system/roles")
public class SystemRoleController {

    private final ISysRoleService roleService;

    /**
     * 构造注入角色服务。
     *
     * @param roleService 角色服务
     */
    public SystemRoleController(ISysRoleService roleService) {
        this.roleService = roleService;
    }

    /**
     * 分页查询角色。
     *
     * <p>includeTenantRoles=false（默认，角色管理页）时平台视角只见平台全局角色——
     * 租户的内置 admin 锚点与客户自建角色都在各租户门户的组织管理中维护，此处不展示；
     * 用户管理的角色选择器需给租户用户挂角色时显式传 true（前端按所编辑用户租户过滤）。</p>
     *
     * @param pageNum            页码
     * @param pageSize           每页条数
     * @param name               角色名称模糊，可空
     * @param includeTenantRoles 是否包含租户角色（默认否）
     * @return 分页角色
     */
    @GetMapping
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    public Result<Page<RoleVO>> page(@RequestParam(defaultValue = "1") int pageNum,
                                    @RequestParam(defaultValue = "10") int pageSize,
                                    @RequestParam(required = false) String name,
                                    @RequestParam(defaultValue = "false") boolean includeTenantRoles) {
        return Result.success(roleService.pageRoles(pageNum, pageSize, name, includeTenantRoles));
    }

    /**
     * 新增角色。
     *
     * @param req 角色信息
     * @return 无数据
     */
    @OpLog(module = "角色管理", action = "新增角色")
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping
    public Result<Void> create(@Valid @RequestBody RoleSaveReq req) {
        roleService.saveRole(req);
        return Result.success();
    }

    /**
     * 修改角色。
     *
     * @param id  角色ID
     * @param req 角色信息
     * @return 无数据
     */
    @OpLog(module = "角色管理", action = "修改角色")
    @SaCheckRole("SUPER_ADMIN")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @Valid @RequestBody RoleSaveReq req) {
        req.setId(id);
        roleService.saveRole(req);
        return Result.success();
    }

    /**
     * 删除角色。
     *
     * @param id 角色ID
     * @return 无数据
     */
    @OpLog(module = "角色管理", action = "删除角色")
    @SaCheckRole("SUPER_ADMIN")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        roleService.deleteRole(id);
        return Result.success();
    }

    /**
     * 给角色分配菜单（全量覆盖）。
     *
     * @param id  角色ID
     * @param req 菜单ID列表
     * @return 无数据
     */
    @OpLog(module = "角色管理", action = "分配菜单")
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/{id}/menus")
    public Result<Void> assignMenus(@PathVariable Long id, @Valid @RequestBody AssignMenusReq req) {
        roleService.assignMenus(id, req.getMenuIds());
        return Result.success();
    }

    /**
     * 查询角色已分配的菜单ID列表。
     *
     * @param id 角色ID
     * @return 菜单ID列表
     */
    @GetMapping("/{id}/menus")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    public Result<List<Long>> menus(@PathVariable Long id) {
        return Result.success(roleService.getMenuIds(id));
    }
}
