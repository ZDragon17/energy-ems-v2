package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * 租户用户管理（组织管理，客户侧入口）：与平台侧 /api/users（超管全视角）共用同一
 * {@link ISysUserService}，服务层按会话分流——非超管只见/只动本租户用户，
 * 不可绑定全局角色（如 SUPER_ADMIN）、不可动平台管理员账号（复审越权防线）。
 */
@RestController
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
@RequestMapping("/api/org/users")
public class OrgUserController {

    private final ISysUserService userService;

    public OrgUserController(ISysUserService userService) {
        this.userService = userService;
    }

    /** 分页查询本租户用户（超管视角下为全量）。 */
    @GetMapping
    public Result<Page<UserVO>> page(@RequestParam(defaultValue = "1") int pageNum,
                                     @RequestParam(defaultValue = "10") int pageSize,
                                     @RequestParam(required = false) String username,
                                     @RequestParam(required = false) String nickname) {
        return Result.success(userService.pageUsers(pageNum, pageSize, username, nickname, null, true));
    }

    /** 新增本租户用户（租户归属/角色绑定由服务层强制）。 */
    @PostMapping
    public Result<Void> create(@Valid @RequestBody UserSaveReq req) {
        userService.saveUser(req);
        return Result.success();
    }

    /**
     * 更新本租户用户。
     *
     * <p>刻意不加 @Valid：update 须先走服务层「平台管理员账号防改」越权校验（403），
     * 参数校验若前置会让越权请求以 400 形态泄露校验先于鉴权的信号
     * （OrgAccessIT.userEscalationBlocked 固化该安全序）；字段完整性由服务层兜底。</p>
     */
    @OpLog(module = "组织管理", action = "更新用户")
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody UserSaveReq req) {
        req.setId(id);
        userService.updateUser(req);
        return Result.success();
    }

    /** 删除本租户用户。 */
    @OpLog(module = "组织管理", action = "删除用户")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        userService.deleteUser(id);
        return Result.success();
    }

    /**
     * 设置用户级菜单覆盖（租户管理员管理本租户用户）：空列表 = 继承角色菜单；
     * 非空 = 用户自定义菜单（仍受租户已开通模块过滤，与模块授权联动）。
     */
    @OpLog(module = "组织管理", action = "设置用户菜单覆盖")
    @PutMapping("/{id}/menus")
    public Result<Void> setMenus(@PathVariable Long id,
                                 @RequestBody com.energy.system.dto.AssignMenusReq req) {
        userService.setUserMenus(id, req.getMenuIds());
        return Result.success();
    }
}
