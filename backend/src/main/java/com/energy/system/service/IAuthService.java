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

    /**
     * 修改当前登录用户密码（个人中心；校验原密码，新密码至少 6 位）。
     *
     * @param oldPassword 原密码
     * @param newPassword 新密码
     */
    void changePassword(String oldPassword, String newPassword);

    /**
     * 更新当前登录用户个人信息（个人中心；null 字段不更新）。
     *
     * @param nickname 昵称（可空）
     * @param phone    手机号（可空）
     * @param email    邮箱（可空）
     */
    void updateProfile(String nickname, String phone, String email);
}
