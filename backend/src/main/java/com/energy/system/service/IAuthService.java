package com.energy.system.service;

import com.energy.system.dto.CurrentUserVO;
import com.energy.system.dto.LoginReq;
import com.energy.system.dto.LoginVO;

/**
 * 认证服务：登录、登出、当前用户。
 */
public interface IAuthService {

    /**
     * 用户名密码登录。
     *
     * @param req 登录请求
     * @return token + 用户信息 + 权限码
     */
    LoginVO login(LoginReq req);

    /**
     * 登出当前会话。
     */
    void logout();

    /**
     * 获取当前登录用户基本信息。
     *
     * @return 当前用户
     */
    CurrentUserVO me();
}
