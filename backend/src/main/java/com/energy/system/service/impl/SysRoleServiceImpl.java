package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.exception.BusinessException;
import com.energy.system.dto.RoleSaveReq;
import com.energy.system.dto.RoleVO;
import com.energy.system.entity.SysRole;
import com.energy.system.entity.SysRoleMenu;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysRoleMenuMapper;
import com.energy.system.service.ISysRoleService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 角色服务实现。
 */
@Service
public class SysRoleServiceImpl extends ServiceImpl<SysRoleMapper, SysRole> implements ISysRoleService {

    private final SysRoleMenuMapper roleMenuMapper;

    /**
     * 构造注入角色-菜单 Mapper。
     *
     * @param roleMenuMapper 角色菜单关联 Mapper
     */
    public SysRoleServiceImpl(SysRoleMenuMapper roleMenuMapper) {
        this.roleMenuMapper = roleMenuMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page<RoleVO> pageRoles(int pageNum, int pageSize, String name) {
        LambdaQueryWrapper<SysRole> qw = new LambdaQueryWrapper<>();
        qw.like(StringUtils.hasText(name), SysRole::getName, name);
        qw.orderByDesc(SysRole::getId);
        Page<SysRole> page = page(new Page<>(pageNum, pageSize), qw);
        Page<RoleVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toVO).toList());
        return result;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void saveRole(RoleSaveReq req) {
        SysRole role = new SysRole();
        role.setId(req.getId());
        role.setCode(req.getCode());
        role.setName(req.getName());
        role.setRemark(req.getRemark());
        if (req.getId() == null) {
            baseMapper.insert(role);
        } else {
            if (baseMapper.selectById(req.getId()) == null) {
                throw new BusinessException("角色不存在");
            }
            baseMapper.updateById(role);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRole(Long id) {
        baseMapper.deleteById(id);
        LambdaQueryWrapper<SysRoleMenu> qw = new LambdaQueryWrapper<>();
        qw.eq(SysRoleMenu::getRoleId, id);
        roleMenuMapper.delete(qw);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignMenus(Long roleId, List<Long> menuIds) {
        if (baseMapper.selectById(roleId) == null) {
            throw new BusinessException("角色不存在");
        }
        LambdaQueryWrapper<SysRoleMenu> qw = new LambdaQueryWrapper<>();
        qw.eq(SysRoleMenu::getRoleId, roleId);
        roleMenuMapper.delete(qw);
        if (menuIds == null) {
            return;
        }
        for (Long menuId : menuIds) {
            SysRoleMenu link = new SysRoleMenu();
            link.setRoleId(roleId);
            link.setMenuId(menuId);
            roleMenuMapper.insert(link);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Long> getMenuIds(Long roleId) {
        LambdaQueryWrapper<SysRoleMenu> qw = new LambdaQueryWrapper<>();
        qw.eq(SysRoleMenu::getRoleId, roleId);
        return roleMenuMapper.selectList(qw).stream().map(SysRoleMenu::getMenuId).toList();
    }

    /**
     * 实体转 VO。
     *
     * @param role 角色实体
     * @return VO
     */
    private RoleVO toVO(SysRole role) {
        RoleVO vo = new RoleVO();
        vo.setId(role.getId());
        vo.setCode(role.getCode());
        vo.setName(role.getName());
        vo.setRemark(role.getRemark());
        vo.setCreateTime(role.getCreateTime());
        return vo;
    }
}
