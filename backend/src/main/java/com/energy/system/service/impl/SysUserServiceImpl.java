package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.system.dto.UserSaveReq;
import com.energy.system.dto.UserVO;
import com.energy.system.entity.SysMenu;
import com.energy.system.entity.SysRole;
import com.energy.system.entity.SysRoleMenu;
import com.energy.system.entity.SysUser;
import com.energy.system.entity.SysUserRole;
import com.energy.system.mapper.SysMenuMapper;
import com.energy.system.mapper.SysRoleMenuMapper;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.mapper.SysUserRoleMapper;
import com.energy.system.service.ISysUserService;
import org.springframework.jdbc.core.JdbcTemplate;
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
    private final com.energy.system.mapper.SysRoleMapper roleMapper;
    private final BCryptPasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbcTemplate;
    private final com.energy.common.security.SessionRevocationService sessionRevocation;

    /**
     * 构造注入关联 Mapper 与密码编码器。
     *
     * @param userRoleMapper   用户角色关联 Mapper
     * @param roleMenuMapper   角色菜单关联 Mapper
     * @param menuMapper       菜单 Mapper
     * @param roleMapper       角色 Mapper（角色绑定越权校验：全局角色仅平台侧可绑）
     * @param passwordEncoder  BCrypt 编码器
     * @param jdbcTemplate     JdbcTemplate（租户名映射等只读查询）
     * @param sessionRevocation 撤权入口：提交后失效目标用户会话，回滚不误踢
     */
    public SysUserServiceImpl(SysUserRoleMapper userRoleMapper,
                             SysRoleMenuMapper roleMenuMapper,
                             SysMenuMapper menuMapper,
                             com.energy.system.mapper.SysRoleMapper roleMapper,
                             BCryptPasswordEncoder passwordEncoder,
                             JdbcTemplate jdbcTemplate,
                             com.energy.common.security.SessionRevocationService sessionRevocation) {
        this.userRoleMapper = userRoleMapper;
        this.roleMenuMapper = roleMenuMapper;
        this.menuMapper = menuMapper;
        this.roleMapper = roleMapper;
        this.passwordEncoder = passwordEncoder;
        this.jdbcTemplate = jdbcTemplate;
        this.sessionRevocation = sessionRevocation;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page<UserVO> pageUsers(int pageNum, int pageSize, String username, String nickname, String phone,
                                  boolean includeTenantUsers) {
        LambdaQueryWrapper<SysUser> qw = new LambdaQueryWrapper<>();
        // 用户/角色各自管理（租户隔离）：非超管只见本租户用户；
        // 平台视角默认只见平台自身租户（tenant 1）的账号——客户的账号归各自门户的
        // 组织管理维护，平台页平铺它们违反「平台只管平台自己的对象」的定界
        // （客户管理员密码重置走客户管理）；includeTenantUsers=true 才拿全量。
        if (TenantContextHolder.isTenantScoped()) {
            qw.eq(SysUser::getTenantId, TenantContext.getTenantId());
        } else if (!includeTenantUsers) {
            qw.eq(SysUser::getTenantId, 1L);
        }
        qw.like(StringUtils.hasText(username), SysUser::getUsername, username);
        qw.like(StringUtils.hasText(nickname), SysUser::getNickname, nickname);
        qw.like(StringUtils.hasText(phone), SysUser::getPhone, phone);
        qw.orderByDesc(SysUser::getId);
        Page<SysUser> page = page(new Page<>(pageNum, pageSize), qw);

        List<Long> userIds = page.getRecords().stream().map(SysUser::getId).toList();
        Map<Long, List<Long>> roleMap = roleIdsByUserIds(userIds);
        // 租户名映射（平台全视角区分归属）：一次性拉取 sys_tenant，避免 N+1
        Map<Long, String> tenantNameMap = jdbcTemplate.query(
                "SELECT id, name FROM sys_tenant WHERE deleted = 0",
                rs -> {
                    java.util.LinkedHashMap<Long, String> m = new java.util.LinkedHashMap<>();
                    while (rs.next()) {
                        m.put(rs.getLong("id"), rs.getString("name"));
                    }
                    return m;
                });

        Page<UserVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        List<UserVO> records = page.getRecords().stream().map(u -> {
            UserVO vo = toVO(u);
            vo.setRoleIds(roleMap.getOrDefault(u.getId(), Collections.emptyList()));
            vo.setTenantName(tenantNameMap.getOrDefault(u.getTenantId(), "租户 " + u.getTenantId()));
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
        // 管理员设置的初始密码属临时口令：首登强制改密（V55）
        user.setPasswordChanged(Boolean.FALSE);
        // 用户级菜单覆盖：仅保存非空覆盖；空/NULL = 继承角色菜单
        if (req.getMenuIds() != null && !req.getMenuIds().isEmpty()) {
            user.setMenuIds(joinIds(req.getMenuIds()));
        }
        // 租户隔离：非超管建的用户强制归属本租户（防跨租户写入）
        user.setTenantId(TenantContextHolder.isTenantScoped()
                ? TenantContext.getTenantId() : (req.getTenantId() == null ? 1L : req.getTenantId()));
        try {
            baseMapper.insert(user);
            replaceRoles(user.getId(), req.getRoleIds());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发同名创建（R155b 实证：租户开通双线程同 username 穿透 check-then-insert
            // 的查重窗口，撞 sys_user.username UNIQUE 抛 500）→ 转 400 业务语义
            throw new BusinessException(400, "用户名已存在（并发创建冲突）：" + req.getUsername());
        }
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
            throw new BusinessException(404, "用户不存在");
        }
        assertUserMutable(user);
        user.setNickname(req.getNickname());
        user.setPhone(req.getPhone());
        user.setEmail(req.getEmail());
        // 用户级菜单覆盖：非空 = 覆盖角色菜单；空/NULL = 继承角色菜单（清空）
        if (req.getMenuIds() != null) {
            user.setMenuIds(req.getMenuIds().isEmpty() ? null : joinIds(req.getMenuIds()));
        }
        if (req.getStatus() != null) {
            user.setStatus(req.getStatus());
        }
        if (StringUtils.hasText(req.getPassword())) {
            user.setPassword(passwordEncoder.encode(req.getPassword()));
            // 重置密码 = 新临时口令：目标用户下次登录强制改密（V55）
            user.setPasswordChanged(Boolean.FALSE);
        }
        // 停用/重置密码/菜单覆盖/角色绑定变更都会改变目标用户的权限数据面：
        // 撤权必须在事务提交后执行，避免 DB 回滚时用户已被踢出（安全不变量不等于“必须立即踢”）。
        // 写库必须先于撤权判定：本方法是 updateUser 唯一持久化点（R153 曾缺失致全字段静默丢失）。
        baseMapper.updateById(user);
        boolean disabled = user.getStatus() != null && user.getStatus() == 0;
        boolean passwordReset = StringUtils.hasText(req.getPassword());
        boolean menuScopeChanged = req.getMenuIds() != null;
        boolean roleChanged = req.getRoleIds() != null;
        if (disabled || passwordReset || menuScopeChanged || roleChanged) {
            sessionRevocation.revokeUserAfterCommit(user.getId());
        }
        // menuIds 清空（[]→null）必须显式 SET：updateById 默认跳过 null 字段，
        // 「清空覆盖、继承角色菜单」的语义会静默失效（与 setUserMenus 的显式 SET 同口径）
        if (req.getMenuIds() != null && req.getMenuIds().isEmpty()) {
            baseMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getId, user.getId())
                    .set(SysUser::getMenuIds, null));
        }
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
        SysUser user = baseMapper.selectById(id);
        if (user == null) {
            return;
        }
        assertUserMutable(user);
        baseMapper.deleteById(id);
        LambdaQueryWrapper<SysUserRole> qw = new LambdaQueryWrapper<>();
        qw.eq(SysUserRole::getUserId, id);
        userRoleMapper.delete(qw);
        // 删号即全端下线：checkLogin 只验会话不验账号存在性，被删账号的已复制 token
        // 原本可存活至 24h 超时（降权超管的读面尤其大）；提交后注销，回滚不误踢
        sessionRevocation.revokeUserAfterCommit(id);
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
        vo.setMenuIds(parseIds(user.getMenuIds()));
        vo.setCreateTime(user.getCreateTime());
        return vo;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setUserMenus(Long userId, List<Long> menuIds) {
        SysUser user = baseMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(404, "用户不存在");
        }
        assertUserMutable(user);
        // 空/NULL = 清空覆盖，恢复继承角色菜单。
        // 注意：updateById 对 null 字段默认不更新（NOT_NULL 策略），清空须显式 SET
        String raw = menuIds == null || menuIds.isEmpty() ? null : joinIds(menuIds);
        LambdaUpdateWrapper<SysUser> uw = new LambdaUpdateWrapper<>();
        uw.eq(SysUser::getId, userId).set(SysUser::getMenuIds, raw);
        baseMapper.update(null, uw);
        // 用户级菜单覆盖改变后失效目标用户会话，提交后生效；回滚不误踢
        sessionRevocation.revokeUserAfterCommit(userId);
    }

    /** 菜单ID列表 → 逗号分隔串（去重、排序稳定）。 */
    private String joinIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** 逗号分隔串 → 菜单ID列表（去空、忽略非法段）。 */
    private List<Long> parseIds(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        List<Long> ids = new java.util.ArrayList<>();
        for (String s : raw.split(",")) {
            try {
                ids.add(Long.parseLong(s.trim()));
            } catch (NumberFormatException ignored) {
                // 忽略脏数据段
            }
        }
        return ids.isEmpty() ? null : ids;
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
        // 越权防线（用户/角色各自管理）：非超管只能绑定本租户的租户私有角色（TENANT）——
        // 平台全局角色（PLATFORM，如 SUPER_ADMIN）绑定仅平台侧可为；
        // TENANT 角色还须归属校验，否则租户 A 的 admin 可把租户 B 的私有角色绑给 A 的用户。
        // R159b 实证（P1 提权）：超管路径曾完全跳过归属校验——在 org 路径把租户 B 的 admin
        // 锚点（TENANT 角色绑给租户 A 用户）→ 该用户登录即获 admin 角色码（提权面）。
        // 修正为「TENANT 角色一律校验归属与用户租户一致」，超管也不例外（开通向导场景
        // 用户与角色同属新租户，天然满足）。
        boolean scoped = TenantContextHolder.isTenantScoped();
        Long sessionTenant = TenantContext.getTenantId();
        for (Long roleId : roleIds) {
            SysRole role = roleMapper.selectById(roleId);
            if (scoped) {
                Long myTenant = TenantContext.getTenantId();
                if (role == null || !"TENANT".equals(role.getScope())
                        || (myTenant != null && role.getTenantId() != null && !myTenant.equals(role.getTenantId()))) {
                    throw new BusinessException(403, "无权绑定平台全局角色或他租户角色");
                }
            } else if (role != null && "TENANT".equals(role.getScope())) {
                // 超管绑定 TENANT 角色：须与被操作用户的租户一致（org 路径=会话租户）
                Long userTenant = TenantContextHolder.isTenantScoped() ? sessionTenant
                        : (baseMapper.selectById(userId) != null
                                ? baseMapper.selectById(userId).getTenantId() : sessionTenant);
                if (role.getTenantId() == null || userTenant == null
                        || !role.getTenantId().equals(userTenant)) {
                    throw new BusinessException(403,
                            "不得绑定他租户的租户私有角色: roleId=" + roleId);
                }
            }
            SysUserRole link = new SysUserRole();
            link.setUserId(userId);
            link.setRoleId(roleId);
            userRoleMapper.insert(link);
        }
    }

    /**
     * 非超管的用户改/删防线：只能动本租户用户，且不得动平台管理员账号
     * （username=admin 为平台侧账号，防客户管理员改密/删号接管平台）。
     */
    private void assertUserMutable(SysUser target) {
        if (!TenantContextHolder.isTenantScoped()) {
            return;
        }
        if (!TenantContext.getTenantId().equals(target.getTenantId())) {
            throw new BusinessException(404, "用户不存在");
        }
        if ("admin".equals(target.getUsername())) {
            throw new BusinessException(403, "平台管理员账号不可由租户修改");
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
