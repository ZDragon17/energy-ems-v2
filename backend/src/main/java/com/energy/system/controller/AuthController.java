package com.energy.system.controller;

import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.system.dto.CurrentUserVO;
import com.energy.system.dto.LoginReq;
import com.energy.system.dto.LoginVO;
import com.energy.system.service.IAuthService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口：登录 / 登出 / 当前用户。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final IAuthService authService;

    /**
     * 构造注入认证服务。
     *
     * @param authService 认证服务
     */
    public AuthController(IAuthService authService) {
        this.authService = authService;
    }

    /**
     * 用户名密码登录（匿名放行）。
     *
     * @param req 登录请求
     * @return token + 用户信息 + 权限码
     */
    @OpLog(module = "认证", action = "用户登录")
    @PostMapping("/login")
    public Result<LoginVO> login(@Valid @RequestBody LoginReq req) {
        return Result.success(authService.login(req));
    }

    /**
     * 登出当前会话。
     *
     * @return 无数据
     */
    @OpLog(module = "认证", action = "用户登出")
    @PostMapping("/logout")
    public Result<Void> logout() {
        authService.logout();
        return Result.success();
    }

    /**
     * 获取当前登录用户基本信息。
     *
     * @return 当前用户
     */
    @GetMapping("/me")
    public Result<CurrentUserVO> me() {
        return Result.success(authService.me());
    }
}
