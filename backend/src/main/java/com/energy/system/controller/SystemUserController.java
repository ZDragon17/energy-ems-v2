package com.energy.system.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.system.dto.UserSaveReq;
import com.energy.system.dto.UserVO;
import com.energy.system.service.ISysUserService;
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

/**
 * 用户管理接口：分页 / 增 / 改 / 删。
 */
@RestController
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequestMapping("/api/system/users")
public class SystemUserController {

    private final ISysUserService userService;

    /**
     * 构造注入用户服务。
     *
     * @param userService 用户服务
     */
    public SystemUserController(ISysUserService userService) {
        this.userService = userService;
    }

    /**
     * 分页查询用户。
     *
     * @param pageNum  页码，默认1
     * @param pageSize 每页条数，默认10
     * @param username 登录名模糊，可空
     * @param nickname 昵称模糊，可空
     * @param phone    手机号模糊，可空
     * @param includeTenantUsers 平台视角是否包含客户租户账号，默认否（只见平台自身账号）
     * @return 分页用户（不含密码，手机号脱敏）
     */
    @GetMapping
    public Result<Page<UserVO>> page(@RequestParam(defaultValue = "1") int pageNum,
                                    @RequestParam(defaultValue = "10") int pageSize,
                                    @RequestParam(required = false) String username,
                                    @RequestParam(required = false) String nickname,
                                    @RequestParam(required = false) String phone,
                                    @RequestParam(defaultValue = "false") boolean includeTenantUsers) {
        return Result.success(userService.pageUsers(pageNum, pageSize, username, nickname, phone,
                includeTenantUsers));
    }

    /**
     * 新增用户。
     *
     * @param req 用户信息
     * @return 无数据
     */
    @OpLog(module = "用户管理", action = "新增用户")
    @PostMapping
    public Result<Void> create(@Valid @RequestBody UserSaveReq req) {
        userService.saveUser(req);
        return Result.success();
    }

    /**
     * 修改用户（不传密码则不改密码）。
     *
     * @param id  用户ID
     * @param req 用户信息
     * @return 无数据
     */
    @OpLog(module = "用户管理", action = "修改用户")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @Valid @RequestBody UserSaveReq req) {
        req.setId(id);
        userService.updateUser(req);
        return Result.success();
    }

    /**
     * 删除用户（逻辑删除）。
     *
     * @param id 用户ID
     * @return 无数据
     */
    @OpLog(module = "用户管理", action = "删除用户")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        userService.deleteUser(id);
        return Result.success();
    }

    /**
     * 设置用户级菜单覆盖：空列表 = 清空覆盖（继承角色菜单）；非空 = 用户自定义菜单。
     * 可选项受租户已开通模块过滤（前端按可见菜单树勾选），与模块授权联动。
     *
     * @param id  用户ID
     * @param req 菜单ID列表
     * @return 无数据
     */
    @OpLog(module = "用户管理", action = "设置用户菜单")
    @PutMapping("/{id}/menus")
    public Result<Void> setMenus(@PathVariable Long id,
                                 @RequestBody com.energy.system.dto.AssignMenusReq req) {
        userService.setUserMenus(id, req.getMenuIds());
        return Result.success();
    }
}
