package com.energy.site.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.common.security.AccessCodes;
import com.energy.site.dto.UserSiteBindReq;
import com.energy.site.service.IUserSiteService;
import com.energy.system.aop.OpLog;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户-站点绑定接口。
 */
@RestController
public class UserSiteController {

    private final IUserSiteService userSiteService;

    /**
     * 构造注入用户站点绑定服务。
     *
     * @param userSiteService 绑定服务
     */
    public UserSiteController(IUserSiteService userSiteService) {
        this.userSiteService = userSiteService;
    }

    /**
     * 为用户全量绑定站点。
     *
     * @param userId  用户ID
     * @param req     站点ID列表
     * @return 无数据
     */
    @OpLog(module = "站点管理", action = "分配用户站点")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/api/users/{userId}/sites")
    public Result<Void> bind(@PathVariable Long userId, @Valid @RequestBody UserSiteBindReq req) {
        userSiteService.bind(userId, req.getSiteIds());
        return Result.success();
    }

    /**
     * 查询用户已绑定的站点ID列表（本人或管理员）。
     *
     * @param userId 用户ID
     * @return 站点ID列表
     */
    @GetMapping("/api/users/{userId}/sites")
    public Result<List<Long>> list(@PathVariable Long userId) {
        // 站点绑定即数据可见范围，非本人查询等同横向越权探查
        // （getLoginIdAsLong 返回基本型 long，直接 != 比较，Long 侧自动拆箱）
        if (StpUtil.getLoginIdAsLong() != userId) {
            StpUtil.checkRoleOr(AccessCodes.ROLE_TENANT_ADMIN, AccessCodes.ROLE_SUPER_ADMIN);
        }
        return Result.success(userSiteService.getSiteIds(userId));
    }
}
