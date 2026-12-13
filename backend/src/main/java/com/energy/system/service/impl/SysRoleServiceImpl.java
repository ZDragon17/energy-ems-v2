package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.system.dto.RoleSaveReq;
import com.energy.system.dto.RoleVO;
import com.energy.system.entity.SysRole;
import com.energy.system.entity.SysRoleMenu;
import com.energy.system.entity.SysUserRole;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysRoleMenuMapper;
import com.energy.system.mapper.SysUserRoleMapper;
import com.energy.system.service.ISysRoleService;
import org.springframework.jdbc.core.JdbcTemplate;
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
    private final SysUserRoleMapper userRoleMapper;
    private final JdbcTemplate jdbcTemplate;
    private final com.energy.common.security.SessionRevocationService sessionRevocation;
    /**
     * 构造注入角色-菜单 Mapper。
     *
     * @param roleMenuMapper 角色菜单关联 Mapper
     */
    public SysRoleServiceImpl(SysRoleMenuMapper roleMenuMapper,
                             SysUserRoleMapper userRoleMapper,
                             JdbcTemplate jdbcTemplate,
                             com.energy.common.security.SessionRevocationService sessionRevocation) {
        this.roleMenuMapper = roleMenuMapper;
        this.userRoleMapper = userRoleMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.sessionRevocation = sessionRevocation;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page<RoleVO> pageRoles(int pageNum, int pageSize, String name, boolean includeTenantRoles) {
        LambdaQueryWrapper<SysRole> qw = new LambdaQueryWrapper<>();
        // 用户/角色各自管理：非超管只见本租户私有角色（PLATFORM 全局角色由平台侧维护）
        if (TenantContextHolder.isTenantScoped()) {
            qw.eq(SysRole::getScope, "TENANT");
            qw.eq(SysRole::getTenantId, TenantContext.getTenantId());
        } else if (!includeTenantRoles) {
            // 平台角色管理页只展示平台全局角色（所见即所得）：租户的角色——开通自带的
            // admin 锚点与客户自建角色——都在各自客户门户的组织管理中维护，
            // 平铺到平台页只会产生同名噪音与越界观感。
            // 需要租户角色清单的场景（平台用户管理给租户用户挂角色）显式传
            // includeTenantRoles=true，由前端按所编辑用户租户过滤展示。
            qw.eq(SysRole::getScope, "PLATFORM");
        }
        qw.like(StringUtils.hasText(name), SysRole::getName, name);
        qw.orderByDesc(SysRole::getId);
        Page<SysRole> page = page(new Page<>(pageNum, pageSize), qw);
        // 租户名映射（平台全视角区分归属；PLATFORM 全局角色显示「平台」）
        java.util.Map<Long, String> tenantNameMap = jdbcTemplate.query(
                "SELECT id, name FROM sys_tenant WHERE deleted = 0",
                rs -> {
                    java.util.LinkedHashMap<Long, String> m = new java.util.LinkedHashMap<>();
                    while (rs.next()) {
                        m.put(rs.getLong("id"), rs.getString("name"));
                    }
                    return m;
                });
        Page<RoleVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(r -> {
            RoleVO vo = toVO(r);
            vo.setTenantId(r.getTenantId());
            vo.setTenantName("PLATFORM".equals(r.getScope())
                    ? "平台"
                    : tenantNameMap.getOrDefault(r.getTenantId(), "租户 " + r.getTenantId()));
            return vo;
        }).toList());
        return result;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void saveRole(RoleSaveReq req) {
        boolean scoped = TenantContextHolder.isTenantScoped();
        SysRole role = new SysRole();
        role.setId(req.getId());
        role.setCode(req.getCode());
        role.setName(req.getName());
        role.setRemark(req.getRemark());
        if (req.getId() == null) {
            // 保留角色码全视角禁占（SUPER_ADMIN=平台鉴权锚点，admin=租户开通自带锚点）：
            // 平台侧建 admin code 的私有角色会让 assertRoleMutable 的内置保护误伤它，
            // 且与开通流程自动创建的锚点重码造成绑定歧义（R103 走查补）
            if ("SUPER_ADMIN".equalsIgnoreCase(req.getCode()) || "admin".equalsIgnoreCase(req.getCode())) {
                throw new BusinessException(403, "保留角色码不可使用");
            }
            if (scoped) {
                // 租户管理员建角色：强制 TENANT 作用域（归属会话租户）
                role.setTenantId(TenantContext.getTenantId());
                role.setScope("TENANT");
            } else {
                // 平台超管建角色：落 PLATFORM 作用域（平台私有）——此前未设 scope/tenantId，
                // 落库成 TENANT/1，导致「平台角色管理页只展示 PLATFORM」的口径查不到它
                //（R103 走查实证：IT 反查失败），pageRoles 平台页建的角色平台页自己看不到
                role.setTenantId(1L);
                role.setScope("PLATFORM");
            }
            baseMapper.insert(role);
        } else {
            SysRole exist = baseMapper.selectById(req.getId());
            if (exist == null) {
                throw new BusinessException(404, "角色不存在");
            }
            assertRoleMutable(exist);
            // 角色码是鉴权锚点（Sa-Token 按 code 判定角色权限）：更新分支不可改 code，
            // 防止租户管理员把私有角色改码为 SUPER_ADMIN 自我提权（与新建分支保留码校验同口径）
            role.setCode(exist.getCode());
            baseMapper.updateById(role);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRole(Long id) {
        assertRoleMutable(baseMapper.selectById(id));
        // 角色被删除后绑此角色的用户权限集合已变，提交后批量注销，回滚不误踢
        List<Long> affectedUsers = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, id))
                .stream().map(SysUserRole::getUserId).toList();
        baseMapper.deleteById(id);
        LambdaQueryWrapper<SysRoleMenu> qw = new LambdaQueryWrapper<>();
        qw.eq(SysRoleMenu::getRoleId, id);
        roleMenuMapper.delete(qw);
        sessionRevocation.revokeUsersAfterCommit(affectedUsers);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignMenus(Long roleId, List<Long> menuIds) {
        assertRoleMutable(baseMapper.selectById(roleId));
        // 菜单覆盖变化影响绑此角色的全部用户，提交后批量注销以刷新权限快照，回滚不误踢
        List<Long> affectedUsers = userRoleMapper.selectList(
                new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, roleId))
                .stream().map(SysUserRole::getUserId).toList();
        LambdaQueryWrapper<SysRoleMenu> qw = new LambdaQueryWrapper<>();
        qw.eq(SysRoleMenu::getRoleId, roleId);
        roleMenuMapper.delete(qw);
        if (menuIds == null) {
            sessionRevocation.revokeUsersAfterCommit(affectedUsers);
            return;
        }
        for (Long menuId : menuIds) {
            SysRoleMenu link = new SysRoleMenu();
            link.setRoleId(roleId);
            link.setMenuId(menuId);
            roleMenuMapper.insert(link);
        }
        sessionRevocation.revokeUsersAfterCommit(affectedUsers);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Long> getMenuIds(Long roleId) {
        // 与 pageRoles 同口径：租户侧不可读平台全局角色/他租户角色的菜单分配（404 防探测）
        assertRoleMutable(baseMapper.selectById(roleId));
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
    /**
     * 非超管的角色改/删/分配防线：只能动本租户私有角色——全局角色
     * （tenant_id=平台归属，如 SUPER_ADMIN）改删/改菜单仅平台侧可为。
     */
    private void assertRoleMutable(SysRole role) {
        if (role == null) {
            throw new BusinessException(404, "角色不存在");
        }
        // 内置保护角色（SUPER_ADMIN / 各租户开通自带 admin 锚点）任何视角均不可改删：
        // 实测缺陷（R103）：超管在平台角色页删掉了 id=1 的 SUPER_ADMIN——角色码是 Sa-Token
        // 鉴权锚点，锚点被软删后登录角色判定直接失效。更新/删除/分配菜单三处共用本守卫。
        if ("SUPER_ADMIN".equals(role.getCode()) || "admin".equals(role.getCode())) {
            throw new BusinessException(403, "内置保留角色不可修改或删除");
        }
        if (TenantContextHolder.isTenantScoped()) {
            // 平台全局角色或他租户角色对客户侧不可见不可动：404 防探测（不泄露存在性）
            if ("PLATFORM".equals(role.getScope())
                    || !TenantContext.getTenantId().equals(role.getTenantId())) {
                throw new BusinessException(404, "角色不存在");
            }
        }
    }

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
