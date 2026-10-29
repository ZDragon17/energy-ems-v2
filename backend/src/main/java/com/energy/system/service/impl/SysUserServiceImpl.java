package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.exception.BusinessException;
import com.energy.system.dto.UserSaveReq;
import com.energy.system.dto.UserVO;
import com.energy.system.entity.SysMenu;
import com.energy.system.entity.SysRoleMenu;
import com.energy.system.entity.SysUser;
import com.energy.system.entity.SysUserRole;
import com.energy.system.mapper.SysMenuMapper;
import com.energy.system.mapper.SysRoleMenuMapper;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.mapper.SysUserRoleMapper;
import com.energy.system.service.ISysUserService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 系统用户服务实现。
 */
@Service
public class SysUserServiceImpl extends ServiceImpl<SysUserMapper, SysUser> implements ISysUserService {

    private final SysUserRoleMapper userRoleMapper;
    private final SysRoleMenuMapper roleMenuMapper;
    private final SysMenuMapper menuMapper;
    private final BCryptPasswordEncoder passwordEncoder;

    /**
     * 构造注入关联 Mapper 与密码编码器。
     *
     * @param userRoleMapper   用户角色关联 Mapper
     * @param roleMenuMapper   角色菜单关联 Mapper
     * @param menuMapper       菜单 Mapper
     * @param passwordEncoder  BCrypt 编码器
     */
    public SysUserServiceImpl(SysUserRoleMapper userRoleMapper,
                             SysRoleMenuMapper roleMenuMapper,
                             SysMenuMapper menuMapper,
                             BCryptPasswordEncoder passwordEncoder) {
        this.userRoleMapper = userRoleMapper;
        this.roleMenuMapper = roleMenuMapper;
        this.menuMapper = menuMapper;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page<UserVO> pageUsers(int pageNum, int pageSize, String username, String nickname, String phone) {
        LambdaQueryWrapper<SysUser> qw = new LambdaQueryWrapper<>();
        qw.like(StringUtils.hasText(username), SysUser::getUsername, username);
        qw.like(StringUtils.hasText(nickname), SysUser::getNickname, nickname);
        qw.like(StringUtils.hasText(phone), SysUser::getPhone, phone);
        qw.orderByDesc(SysUser::getId);
        Page<SysUser> page = page(new Page<>(pageNum, pageSize), qw);

        List<Long> userIds = page.getRecords().stream().map(SysUser::getId).toList();
        Map<Long, List<Long>> roleMap = roleIdsByUserIds(userIds);

        Page<UserVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<UserVO> records = page.getRecords().stream().map(u -> {
            UserVO vo = toVO(u);
            vo.setRoleIds(roleMap.getOrDefault(u.getId(), Collections.emptyList()));
            return vo;
        }).toList();
        result.setRecords(records);
        return result;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveUser(UserSaveReq req) {
        LambdaQueryWrapper<SysUser> qw = new LambdaQueryWrapper<>();
        qw.eq(SysUser::getUsername, req.getUsername());
        if (baseMapper.selectCount(qw) > 0) {
            throw new BusinessException("用户名已存在：" + req.getUsername());
        }
        if (!StringUtils.hasText(req.getPassword())) {
            throw new BusinessException("初始密码不能为空");
        }
        SysUser user = new SysUser();
        user.setUsername(req.getUsername());
        user.setNickname(req.getNickname());
        user.setPhone(req.getPhone());
        user.setEmail(req.getEmail());
        user.setStatus(req.getStatus() == null ? 1 : req.getStatus());
        user.setPassword(passwordEncoder.encode(req.getPassword()));
        baseMapper.insert(user);
        replaceRoles(user.getId(), req.getRoleIds());
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateUser(UserSaveReq req) {
        if (req.getId() == null) {
            throw new BusinessException("用户ID不能为空");
        }
        SysUser user = baseMapper.selectById(req.getId());
        if (user == null) {
            throw new BusinessException("用户不存在");
        }
        user.setNickname(req.getNickname());
        user.setPhone(req.getPhone());
        user.setEmail(req.getEmail());
        if (req.getStatus() != null) {
            user.setStatus(req.getStatus());
        }
        if (StringUtils.hasText(req.getPassword())) {
            user.setPassword(passwordEncoder.encode(req.getPassword()));
        }
        baseMapper.updateById(user);
        if (req.getRoleIds() != null) {
            replaceRoles(user.getId(), req.getRoleIds());
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteUser(Long id) {
        baseMapper.deleteById(id);
        LambdaQueryWrapper<SysUserRole> qw = new LambdaQueryWrapper<>();
        qw.eq(SysUserRole::getUserId, id);
        userRoleMapper.delete(qw);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> getPerms(Long userId) {
        SysUser user = baseMapper.selectById(userId);
        Set<String> perms = new HashSet<>();
        List<SysMenu> menus;
        if (user != null && "admin".equals(user.getUsername())) {
            menus = menuMapper.selectList(null);
        } else {
            LambdaQueryWrapper<SysUserRole> urQw = new LambdaQueryWrapper<>();
            urQw.eq(SysUserRole::getUserId, userId);
            List<SysUserRole> urs = userRoleMapper.selectList(urQw);
            if (urs.isEmpty()) {
                return perms;
            }
            List<Long> roleIds = urs.stream().map(SysUserRole::getRoleId).toList();
            LambdaQueryWrapper<SysRoleMenu> rmQw = new LambdaQueryWrapper<>();
            rmQw.in(SysRoleMenu::getRoleId, roleIds);
            List<Long> menuIds = roleMenuMapper.selectList(rmQw).stream()
                    .map(SysRoleMenu::getMenuId).distinct().toList();
            if (menuIds.isEmpty()) {
                return perms;
            }
            menus = menuMapper.selectBatchIds(menuIds);
        }
        menus.stream()
                .map(SysMenu::getPerm)
                .filter(p -> StringUtils.hasText(p))
                .forEach(perms::add);
        return perms;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public UserVO toVO(SysUser user) {
        UserVO vo = new UserVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        vo.setNickname(user.getNickname());
        vo.setPhone(maskPhone(user.getPhone()));
        vo.setEmail(user.getEmail());
        vo.setStatus(user.getStatus());
        vo.setTenantId(user.getTenantId());
        vo.setCreateTime(user.getCreateTime());
        return vo;
    }

    /**
     * 全量替换用户的角色绑定。
     *
     * @param userId  用户ID
     * @param roleIds 角色ID列表
     */
    private void replaceRoles(Long userId, List<Long> roleIds) {
        LambdaQueryWrapper<SysUserRole> qw = new LambdaQueryWrapper<>();
        qw.eq(SysUserRole::getUserId, userId);
        userRoleMapper.delete(qw);
        if (roleIds == null) {
            return;
        }
        for (Long roleId : roleIds) {
            SysUserRole link = new SysUserRole();
            link.setUserId(userId);
            link.setRoleId(roleId);
            userRoleMapper.insert(link);
        }
    }

    /**
     * 批量查询用户的角色ID映射。
     *
     * @param userIds 用户ID列表
     * @return userId -> roleIds
     */
    private Map<Long, List<Long>> roleIdsByUserIds(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        LambdaQueryWrapper<SysUserRole> qw = new LambdaQueryWrapper<>();
        qw.in(SysUserRole::getUserId, userIds);
        return userRoleMapper.selectList(qw).stream()
                .collect(Collectors.groupingBy(SysUserRole::getUserId,
                        Collectors.mapping(SysUserRole::getRoleId, Collectors.toList())));
    }

    /**
     * 手机号脱敏：中间4位打码，如 138****1234。
     *
     * @param phone 原始手机号
     * @return 脱敏后手机号
     */
    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
