package com.energy.system.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.config.SaTokenConfigure;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.common.spi.VisibleSitesProvider;
import com.energy.common.support.ClientIp;
import com.energy.system.dto.CurrentUserVO;
import com.energy.system.dto.LoginReq;
import com.energy.system.dto.LoginVO;
import com.energy.system.entity.SysUser;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.service.IAuthService;
import com.energy.system.service.ISysUserService;
import com.energy.system.service.LoginRateLimiter;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 认证服务实现。
 *
 * <p>登录成功后写入 TenantContext（租户、用户、可见站点集合），
 * 后续模块查询业务数据时按站点集合做数据隔离。</p>
 */
@Service
public class AuthServiceImpl implements IAuthService {

    private final SysUserMapper userMapper;
    private final ISysUserService userService;
    private final VisibleSitesProvider visibleSitesProvider;
    private final com.energy.common.spi.TenantModuleProvider tenantModuleProvider;
    private final com.energy.system.mapper.SysRoleMapper sysRoleMapper;
    private final BCryptPasswordEncoder passwordEncoder;
    private final LoginRateLimiter loginRateLimiter;
    private final com.energy.system.service.TenantAccessService tenantAccessService;
    private final com.energy.common.security.SessionRevocationService sessionRevocation;

    /**
     * 构造注入依赖。
     *
     * @param userMapper      用户 Mapper
     * @param userService     用户服务（取权限码）
     * @param visibleSitesProvider 可见站点 SPI（site 模块实现，system 不直依赖 site 以免成环）
     * @param passwordEncoder BCrypt 编码器
     * @param loginRateLimiter 登录限流器（防撞库）
     */
    public AuthServiceImpl(SysUserMapper userMapper,
                          ISysUserService userService,
                          VisibleSitesProvider visibleSitesProvider,
                          com.energy.common.spi.TenantModuleProvider tenantModuleProvider,
                          com.energy.system.mapper.SysRoleMapper sysRoleMapper,
                          BCryptPasswordEncoder passwordEncoder,
                          LoginRateLimiter loginRateLimiter,
                          com.energy.system.service.TenantAccessService tenantAccessService,
                          com.energy.common.security.SessionRevocationService sessionRevocation) {
        this.userMapper = userMapper;
        this.userService = userService;
        this.visibleSitesProvider = visibleSitesProvider;
        this.tenantModuleProvider = tenantModuleProvider;
        this.sysRoleMapper = sysRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.loginRateLimiter = loginRateLimiter;
        this.tenantAccessService = tenantAccessService;
        this.sessionRevocation = sessionRevocation;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public LoginVO login(LoginReq req) {
        // 撞库防护：窗口内失败达阈值的账号直接拒绝，不再查库
        String clientIp = ClientIp.current();
        loginRateLimiter.checkBlocked(req.getUsername(), clientIp);
        // ThreadLocal 卫生（R179）：/api/auth/login 在拦截器 ANON 白名单内，此前
        // TenantContextInterceptor 对其整体跳过，本方法写入的租户上下文若不清理会随
        // Tomcat 线程回池串给下一个匿名请求（/api/white-label/public 按 tenantId 返回
        // 他人租户的品牌）。双保险：此处 finally 清理 + 拦截器不再排除 ANON。
        TenantContext.clear();
        try {
            return doLogin(req, clientIp);
        } finally {
            TenantContext.clear();
        }
    }

    private LoginVO doLogin(LoginReq req, String clientIp) {
        // 登录是系统行为：按用户名查人时尚无租户身份，必须旁路租户行级插件
        TenantContext.setCrossTenant(true);
        LambdaQueryWrapper<SysUser> qw = new LambdaQueryWrapper<>();
        qw.eq(SysUser::getUsername, req.getUsername());
        SysUser user = userMapper.selectOne(qw);
        if (user == null || !passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            loginRateLimiter.recordFailure(req.getUsername(), clientIp);
            throw new BusinessException("用户名或密码错误");
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw new BusinessException(403, "账号已停用，请联系管理员");
        }
        // 租户停用 = 拒绝新登录（账号状态之外的第二道闸；停用提交后本实例缓存立即失效，
        // 多实例最长一个短 TTL 后生效）。校验放在签发 token 之前，不产生可用的半登录会话。
        tenantAccessService.requireActive(user.getTenantId());

        StpUtil.login(user.getId());
        // 登录成功：清该「账号+IP」失败计数，并登记常用 IP
        loginRateLimiter.recordSuccess(req.getUsername(), clientIp);

        // 可见站点集合：null=超管全部；非空集合=仅绑定站点。
        // 存入 Sa-Token 会话，供 TenantContextInterceptor 每请求恢复（跨请求可用）
        List<Long> visibleSiteIds = visibleSitesProvider.visibleSiteIds(user.getId());
        TenantContext.setTenantId(user.getTenantId());
        TenantContext.setUserId(user.getId());
        // 登录流程是系统行为（取权限/角色/模块），不受租户行级插件过滤；后续请求由拦截器按真实身份恢复
        TenantContext.setCrossTenant(true);
        TenantContext.setVisibleSiteIds(
                visibleSiteIds == null ? null : new HashSet<>(visibleSiteIds));
        SaTokenConfigure.storeSession(user.getTenantId(),
                visibleSiteIds == null ? null : new HashSet<>(visibleSiteIds));

        Set<String> perms = userService.getPerms(user.getId());

        // 查询租户有效功能模块（白标裁剪 + 付费授权过期自动降级，与拦截器同口径）。
        // 双角色后台分离：admin 积木 = 平台管理面，非超管剔除（菜单/拦截器/modules 三层一致）
        List<String> modules = scopedModules(user.getTenantId());

        LoginVO vo = new LoginVO();
        vo.setToken(StpUtil.getTokenValue());
        vo.setUser(toCurrentUserVO(user));
        vo.setPermissions(perms);
        // 角色码同步返回（前端 store 用它替代 user.id===1 的硬编码判定）
        vo.setRoles(sysRoleMapper.selectRoleCodesByUserId(user.getId()));
        vo.setModules(modules);
        return vo;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void logout() {
        StpUtil.logout();
        TenantContext.clear();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public CurrentUserVO me() {
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(401, "登录用户不存在");
        }
        CurrentUserVO vo = toCurrentUserVO(user);
        // 会话恢复回填：前端刷新后本地快照可能残缺（升级部署/缓存损坏），
        // 由 /auth/me 重建角色与模块快照，避免路由守卫因信息缺失把用户锁在 404 死页。
        vo.setRoles(sysRoleMapper.selectRoleCodesByUserId(userId));
        vo.setModules(scopedModules(user.getTenantId()));
        return vo;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void changePassword(String oldPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 6) {
            throw new BusinessException("新密码长度不能少于 6 位");
        }
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(401, "登录用户不存在");
        }
        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            throw new BusinessException("原密码错误");
        }
        SysUser upd = new SysUser();
        upd.setId(userId);
        upd.setPassword(passwordEncoder.encode(newPassword));
        // 首登/重置后可自助改密，清除强制改密标记（V55）
        upd.setPasswordChanged(Boolean.TRUE);
        userMapper.updateById(upd);
        // 改密即全端下线（安全不变量）：被盗 token 在 24h 存活期内原有效，改密后撤销全部
        // 会话（含当前），前端收到后续 401 自动回登录页——「改密后必须用新密码重新登录」。
        // 提交后注销：密码写库回滚时不得把用户踢出。
        sessionRevocation.revokeUserAfterCommit(userId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void updateProfile(String nickname, String phone, String email) {
        if (nickname == null && phone == null && email == null) {
            // 无可更新字段：空实体 updateById 会生成空 SET 子句导致 SQL 错误，直接返回
            return;
        }
        Long userId = StpUtil.getLoginIdAsLong();
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(401, "登录用户不存在");
        }
        SysUser upd = new SysUser();
        upd.setId(userId);
        if (nickname != null) {
            upd.setNickname(nickname);
        }
        if (phone != null) {
            upd.setPhone(phone);
        }
        if (email != null) {
            upd.setEmail(email);
        }
        userMapper.updateById(upd);
    }

    /**
     * 租户有效模块快照（登录/me 共用）：过期降级同拦截器口径；
     * 非超管剔除 admin 积木（平台管理面仅平台方可见，双角色后台分离）。
     */
    private List<String> scopedModules(Long tenantId) {
        java.util.List<String> modules = new java.util.ArrayList<>(
                tenantModuleProvider.enabledModules(tenantId));
        if (!TenantContextHolder.isSuperAdmin()) {
            modules.remove("admin");
        }
        return List.copyOf(modules);
    }

    /**
     * 实体转当前用户 VO（手机号脱敏，不含密码）。
     *
     * @param user 用户实体
     * @return VO
     */
    private CurrentUserVO toCurrentUserVO(SysUser user) {
        CurrentUserVO vo = new CurrentUserVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        vo.setNickname(user.getNickname());
        vo.setPhone(SysUserServiceImpl.maskPhone(user.getPhone()));
        vo.setEmail(user.getEmail());
        vo.setTenantId(user.getTenantId());
        // 首登强制改密标记：密码从未修改过（种子超管/管理员新建或重置）即为待改密
        vo.setMustChangePassword(!Boolean.TRUE.equals(user.getPasswordChanged()));
        // 可见站点集合：前端区分「无数据」与「无站点权限」（空集列表页给绑定引导）
        vo.setVisibleSiteIds(visibleSitesProvider.visibleSiteIds(user.getId()));
        return vo;
    }
}
