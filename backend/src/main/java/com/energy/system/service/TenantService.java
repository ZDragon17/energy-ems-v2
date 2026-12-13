package com.energy.system.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.common.support.ClusterSignals;
import com.energy.system.dto.CreateTenantReq;
import com.energy.system.dto.TenantVO;
import com.energy.system.dto.UserSaveReq;
import com.energy.system.dto.WhiteLabelUpdateReq;
import com.energy.system.entity.SysRole;
import com.energy.system.entity.SysTenant;
import com.energy.system.entity.SysUser;
import com.energy.system.entity.SysUserRole;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysTenantMapper;
import com.energy.system.mapper.SysUserRoleMapper;
import com.energy.system.mapper.TenantModuleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 客户管理服务：租户（客户）开通 / 列表 / 基本信息维护 / 白标配置。
 *
 * <p>开通一次完成：租户主表 + 租户管理员角色（code=admin，TENANT 作用域）+ 管理员账号 +
 * 免费模块默认开通 + 勾选付费模块（可选到期日）+ 客户白标。付费模块授权统一走
 * {@code TenantModuleMapper.upsertGrantRaw}（与 {@link LicenseService} 同口径）。
 * 后续模块开通/续费/吊销在平台概览模块抽屉与模块授权页操作（/api/licenses/*，SUPER_ADMIN）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantService {

    /** 租户管理员角色码（与登录角色判定/组织管理门一致） */
    static final String ADMIN_ROLE_CODE = "admin";
    /** 平台自有租户：普通停用入口不可停（否则平台控制面自锁，另设运维路径）。 */
    static final long PLATFORM_TENANT_ID = 1L;
    private final SysTenantMapper tenantMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final TenantModuleMapper tenantModuleMapper;
    private final ISysUserService userService;
    private final ISysWhiteLabelService whiteLabelService;
    private final JdbcTemplate jdbcTemplate;
    private final ClusterSignals clusterSignals;
    private final com.energy.common.security.SessionRevocationService sessionRevocation;
    private final com.energy.common.realtime.RealtimePushService realtimePushService;
    // ==================== 查询 ====================

    /** 客户（租户）列表：主表信息 + 站点数/模块数/管理员/白标名。 */
    public List<TenantVO> list() {
        return jdbcTemplate.query(
                "SELECT t.id, t.name, t.contact, t.phone, t.status, t.create_time, "
                        + "(SELECT COUNT(*) FROM site s WHERE s.deleted = 0 AND s.tenant_id = t.id) AS site_count, "
                        + "(SELECT COUNT(*) FROM tenant_module tm WHERE tm.enabled = 1 AND tm.tenant_id = t.id) AS module_count, "
                        + "(SELECT MIN(u.username) FROM sys_user u "
                        + "   JOIN sys_user_role ur ON ur.user_id = u.id "
                        + "   JOIN sys_role r ON r.id = ur.role_id AND r.code = '" + ADMIN_ROLE_CODE + "' AND r.tenant_id = t.id "
                        + "  WHERE u.deleted = 0 AND u.tenant_id = t.id) AS admin_username, "
                        + "(SELECT wl.system_name FROM sys_white_label wl WHERE wl.tenant_id = t.id LIMIT 1) AS white_label_name "
                        + "FROM sys_tenant t WHERE t.deleted = 0 ORDER BY t.id",
                (rs, i) -> {
                    TenantVO vo = new TenantVO();
                    vo.setId(rs.getLong("id"));
                    vo.setName(rs.getString("name"));
                    vo.setContact(rs.getString("contact"));
                    vo.setPhone(rs.getString("phone"));
                    vo.setStatus(rs.getInt("status"));
                    java.sql.Timestamp ts = rs.getTimestamp("create_time");
                    vo.setCreateTime(ts == null ? null : ts.toLocalDateTime());
                    vo.setSiteCount(rs.getLong("site_count"));
                    vo.setModuleCount(rs.getLong("module_count"));
                    vo.setAdminUsername(rs.getString("admin_username"));
                    vo.setWhiteLabelName(rs.getString("white_label_name"));
                    return vo;
                });
    }

    // ==================== 管理员账号 ====================

    /**
     * 重置客户管理员密码（平台对客户账号的唯一入口）：客户账号本身归客户门户的
     * 组织管理维护，平台只在客户忘记密码时代为重置。复用用户服务的更新路径，
     * 因此自动带上「下次登录强制改密」与「撤销该账号全部会话」两个语义。
     *
     * @param tenantId 客户ID
     * @param password 新临时口令（至少 6 位）
     * @return 被重置的管理员登录名
     */
    @Transactional(rollbackFor = Exception.class)
    public String resetAdminPassword(Long tenantId, String password) {
        requireTenant(tenantId);
        if (password == null || password.length() < 6) {
            throw new BusinessException(400, "新密码至少 6 位");
        }
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT u.id FROM sys_user u "
                        + "JOIN sys_user_role ur ON ur.user_id = u.id "
                        + "JOIN sys_role r ON r.id = ur.role_id AND r.code = ? AND r.tenant_id = ? "
                        + "WHERE u.deleted = 0 AND u.tenant_id = ? ORDER BY u.username LIMIT 1",
                Long.class, ADMIN_ROLE_CODE, tenantId, tenantId);
        if (ids.isEmpty()) {
            throw new BusinessException(404, "该客户暂无管理员账号");
        }
        SysUser admin = userService.getById(ids.get(0));
        UserSaveReq req = new UserSaveReq();
        req.setId(admin.getId());
        req.setUsername(admin.getUsername());
        req.setNickname(admin.getNickname());
        req.setPhone(admin.getPhone());
        req.setEmail(admin.getEmail());
        req.setPassword(password);
        userService.updateUser(req);
        return admin.getUsername();
    }

    // ==================== 开通 ====================

    /**
     * 开通客户：租户 + 管理员 + 模块 + 白标一次落地（事务）。
     *
     * @param req 开通向导请求
     * @return 新租户ID
     */
    @Transactional(rollbackFor = Exception.class)
    public Long createTenant(CreateTenantReq req) {
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BusinessException(400, "客户名称必填");
        }
        if (req.getUsername() == null || req.getUsername().isBlank()) {
            throw new BusinessException(400, "管理员登录名必填");
        }
        if (req.getPassword() == null || req.getPassword().length() < 6) {
            throw new BusinessException(400, "初始密码至少 6 位");
        }
        // 复审 CC-06：客户名称查重（并发兜底待 V86 索引，账本已登记）——重名客户
        // 会让租户列表/白标展示混淆
        if (Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM sys_tenant WHERE name = ?)", Boolean.class, req.getName()))) {
            throw new BusinessException(409, "客户名称已存在: " + req.getName());
        }
        Long existing = userService.count(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, req.getUsername()));
        if (existing != null && existing > 0) {
            throw new BusinessException(400, "管理员登录名已存在：" + req.getUsername());
        }
        LocalDateTime expiresAt = optExpiresAt(req.getExpiry());

        // 1. 租户主表
        SysTenant tenant = new SysTenant();
        tenant.setName(req.getName().trim());
        tenant.setContact(req.getContact());
        tenant.setPhone(req.getPhone());
        tenant.setStatus(1);
        tenant.setDeleted(0);
        tenantMapper.insert(tenant);

        // 2. 租户管理员角色（code=admin，TENANT 作用域；角色码非全局唯一，按租户隔离）
        SysRole role = new SysRole();
        role.setTenantId(tenant.getId());
        role.setScope("TENANT");
        role.setCode(ADMIN_ROLE_CODE);
        role.setName("租户管理员");
        role.setRemark("客户开通自动创建");
        role.setDeleted(0);
        roleMapper.insert(role);

        // 3. 管理员账号（BCrypt 由用户服务加密；超管指定租户生效）
        UserSaveReq userReq = new UserSaveReq();
        userReq.setUsername(req.getUsername().trim());
        userReq.setNickname(req.getNickname() == null || req.getNickname().isBlank()
                ? req.getUsername().trim() : req.getNickname().trim());
        userReq.setPassword(req.getPassword());
        userReq.setTenantId(tenant.getId());
        userReq.setRoleIds(List.of(role.getId()));
        userService.saveUser(userReq);

        // 4. 免费模块默认开通 + 勾选付费模块
        for (ModuleCatalog.ModuleDef def : ModuleCatalog.all()) {
            if (def.tier() == ModuleCatalog.Tier.FREE) {
                tenantModuleMapper.upsertGrantRaw(tenant.getId(), def.code(), def.name(), null);
            }
        }
        if (req.getModules() != null) {
            for (String code : req.getModules()) {
                ModuleCatalog.ModuleDef def = ModuleCatalog.byCode(code)
                        .orElseThrow(() -> new BusinessException(400, "未知模块: " + code));
                if (def.tier() != ModuleCatalog.Tier.PREMIUM) {
                    throw new BusinessException(400, "免费模块随租户默认开通，无需勾选: " + code);
                }
                tenantModuleMapper.upsertGrantRaw(tenant.getId(), code, def.name(), expiresAt);
            }
        }

        // 5. 客户白标（缺省取客户名/默认 Logo）
        WhiteLabelUpdateReq wl = req.getWhiteLabel() == null ? new WhiteLabelUpdateReq() : req.getWhiteLabel();
        wl.setSystemName(wl.getSystemName() == null || wl.getSystemName().isBlank()
                ? req.getName().trim() : wl.getSystemName().trim());
        if (wl.getLogoUrl() == null || wl.getLogoUrl().isBlank()) {
            wl.setLogoUrl("/logo.png");
        }
        whiteLabelService.update(wl, tenant.getId());
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.TENANT_STATUS, tenant.getId().toString());
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.TENANT_MODULE, tenant.getId().toString());

        log.info("开通客户: tenantId={}, name={}, admin={}, modules={}, expiry={}",
                tenant.getId(), req.getName(), req.getUsername(), req.getModules(), req.getExpiry());
        return tenant.getId();
    }

    // ==================== 维护 ====================

    /**
     * 更新客户基本信息（名称/联系人/电话/状态）。
     *
     * <p>部分更新语义：仅更新请求中出现的字段（containsKey 判定）——
     * updateById 默认跳过 null 字段，「清空联系人/电话」的意图会静默失效，
     * 故用 UpdateWrapper 显式 set 以支持置空。</p>
     */
    @Transactional(rollbackFor = Exception.class)
    public void updateTenant(Long id, Map<String, Object> body) {
        SysTenant existing = requireTenant(id);
        boolean wasActive = existing.getStatus() == null || existing.getStatus() != 0;
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SysTenant> uw =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SysTenant>()
                        .eq(SysTenant::getId, id);
        if (body.containsKey("name") && body.get("name") != null && !String.valueOf(body.get("name")).isBlank()) {
            uw.set(SysTenant::getName, String.valueOf(body.get("name")).trim());
        }
        if (body.containsKey("contact")) {
            uw.set(SysTenant::getContact, body.get("contact") == null ? null : String.valueOf(body.get("contact")));
        }
        if (body.containsKey("phone")) {
            uw.set(SysTenant::getPhone, body.get("phone") == null ? null : String.valueOf(body.get("phone")));
        }
        Integer newStatus = null;
        if (body.containsKey("status")) {
            if (!(body.get("status") instanceof Number n) || (n.intValue() != 0 && n.intValue() != 1)) {
                throw new BusinessException(400, "租户状态仅支持 0（停用）/1（启用）");
            }
            newStatus = ((Number) body.get("status")).intValue();
            if (newStatus == 0 && id != null && id == PLATFORM_TENANT_ID) {
                throw new BusinessException(403, "平台自有租户不可停用");
            }
            uw.set(SysTenant::getStatus, newStatus);
        }
        tenantMapper.update(null, uw);
        boolean disabling = newStatus != null && newStatus == 0 && wasActive;
        if (newStatus != null) {
            clusterSignals.evictAfterCommit(ClusterSignals.Cache.TENANT_STATUS, id.toString());
        }
        // 停用提交后，全端注销该租户用户并关闭本地 SSE。
        afterCommit(() -> {
            if (disabling) {
                List<Long> tenantUsers = jdbcTemplate.queryForList(
                        "SELECT id FROM sys_user WHERE tenant_id = ? AND deleted = 0", Long.class, id);
                sessionRevocation.revokeUsersNow(tenantUsers);
                realtimePushService.disconnectTenant(id);
                log.info("租户停用: tenantId={}, 注销用户数={}", id, tenantUsers.size());
            }
        });
    }

    /** 事务提交后执行；无事务上下文立即执行。 */
    private void afterCommit(Runnable action) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    /** 查询客户白标配置（平台代配回显；未配置时返回 null，前端按默认值兜底）。 */
    public com.energy.system.dto.WhiteLabelVO getWhiteLabel(Long id) {
        requireTenant(id);
        return whiteLabelService.getByTenant(id);
    }

    /** 配置客户白标（平台代配；开通子功能入口）。 */
    @Transactional(rollbackFor = Exception.class)
    public void updateWhiteLabel(Long id, WhiteLabelUpdateReq req) {
        requireTenant(id);
        if (req.getSystemName() == null || req.getSystemName().isBlank()) {
            throw new BusinessException(400, "系统名称不能为空");
        }
        whiteLabelService.update(req, id);
        log.info("配置客户白标: tenantId={}, systemName={}", id, req.getSystemName());
    }

    // ==================== 内部 ====================

    private SysTenant requireTenant(Long id) {
        SysTenant tenant = tenantMapper.selectById(id);
        if (tenant == null) {
            throw new BusinessException(404, "客户不存在");
        }
        return tenant;
    }

    /** 付费模块统一到期日：yyyy-MM-dd → 当日 23:59:59；为空=永久开通。 */
    private LocalDateTime optExpiresAt(String expiry) {
        if (expiry == null || expiry.isBlank()) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(expiry);
            if (d.isBefore(LocalDate.now().plusDays(1))) {
                throw new BusinessException(400, "授权到期日须晚于今天");
            }
            return d.plusDays(1).atStartOfDay().minusSeconds(1);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BusinessException(400, "到期日格式须为 yyyy-MM-dd");
        }
    }
}
