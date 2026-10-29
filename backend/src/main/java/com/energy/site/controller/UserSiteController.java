package com.energy.site.controller;

import com.energy.common.result.Result;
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
    @PostMapping("/api/users/{userId}/sites")
    public Result<Void> bind(@PathVariable Long userId, @Valid @RequestBody UserSiteBindReq req) {
        userSiteService.bind(userId, req.getSiteIds());
        return Result.success();
    }

    /**
     * 查询用户已绑定的站点ID列表。
     *
     * @param userId 用户ID
     * @return 站点ID列表
     */
    @GetMapping("/api/users/{userId}/sites")
    public Result<List<Long>> list(@PathVariable Long userId) {
        return Result.success(userSiteService.getSiteIds(userId));
    }
}
