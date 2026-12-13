package com.energy.system.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.energy.system.dto.UserSaveReq;
import com.energy.system.dto.UserVO;
import com.energy.system.entity.SysUser;

import java.util.Set;

/**
 * 系统用户服务。
 */
public interface ISysUserService extends IService<SysUser> {

    /**
     * 分页查询用户（手机号返回脱敏）。
     *
     * @param pageNum  页码，从1开始
     * @param pageSize 每页条数
     * @param username 登录名模糊匹配，可空
     * @param nickname 昵称模糊匹配，可空
     * @param phone    手机号模糊匹配，可空
     * @param includeTenantUsers 平台视角是否包含客户租户的账号（仅平台分支生效；租户分支恒只见
     *                           本租户）。平台用户管理页传 false 只见平台自身租户（tenant 1）账号，
     *                           客户账号归各自门户的组织管理维护
     * @return 分页结果（VO，不含密码）
     */
    Page<UserVO> pageUsers(int pageNum, int pageSize, String username, String nickname, String phone,
                           boolean includeTenantUsers);

    /**
     * 新增用户（BCrypt 加密密码）。
     *
     * @param req 用户信息
     */
    void saveUser(UserSaveReq req);

    /**
     * 修改用户（不传 password 则不修改密码）。
     *
     * @param req 用户信息
     */
    void updateUser(UserSaveReq req);

    /**
     * 逻辑删除用户，并解除其角色绑定。
     *
     * @param id 用户ID
     */
    void deleteUser(Long id);

    /**
     * 设置用户级菜单覆盖（与模块授权联动，仍受租户已开通模块过滤）。
     * 空/NULL 表示清空覆盖、恢复继承角色菜单。
     *
     * @param userId  用户ID
     * @param menuIds 用户自定义菜单ID列表（可空=继承角色）
     */
    void setUserMenus(Long userId, java.util.List<Long> menuIds);

    /**
     * 查询用户的权限码集合（admin 返回全部菜单权限码）。
     *
     * @param userId 用户ID
     * @return 权限码集合
     */
    Set<String> getPerms(Long userId);

    /**
     * 实体转 VO（不含密码，手机号脱敏）。
     *
     * @param user 用户实体
     * @return VO
     */
    UserVO toVO(SysUser user);
}
