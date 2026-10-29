package com.energy.common.config;

import cn.dev33.satoken.stp.StpInterface;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.system.entity.SysRole;
import com.energy.system.entity.SysUserRole;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysUserRoleMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Sa-Token 权限/角色数据源：注解鉴权（@SaCheckRole / @SaCheckPermission）的查询入口。
 *
 * <p>角色取自 sys_user_role → sys_role.code；权限取 sys_role_menu → sys_menu.perm
 * （与登录返回的 getPerms 同源，这里为注解校验提供等价实现）。</p>
 */
@Component
@RequiredArgsConstructor
public class StpInterfaceImpl implements StpInterface {

    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysRoleMapper sysRoleMapper;

    /**
     * 权限列表：当前实现与菜单 perm 同源；admin 角色拥有全部（通配 *）。
     *
     * @param loginId   登录ID
     * @param loginType 账号类型
     * @return 权限码列表
     */
    @Override
    public List<String> getPermissionList(Object loginId, String loginType) {
        List<String> roles = getRoleList(loginId, loginType);
        if (roles.contains("admin") || roles.contains("SUPER_ADMIN")) {
            return List.of("*");
        }
        // 普通用户暂无细粒度权限点（菜单 perm 绑定完备后在此接入）
        return new ArrayList<>();
    }

    /**
     * 角色列表：查用户绑定角色的 code 集合。
     *
     * @param loginId   登录ID
     * @param loginType 账号类型
     * @return 角色 code 列表
     */
    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        Long userId = Long.valueOf(String.valueOf(loginId));
        List<SysUserRole> links = sysUserRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        if (links.isEmpty()) {
            return new ArrayList<>();
        }
        List<Long> roleIds = links.stream().map(SysUserRole::getRoleId).toList();
        return sysRoleMapper.selectBatchIds(roleIds)
                .stream().map(SysRole::getCode).toList();
    }
}
