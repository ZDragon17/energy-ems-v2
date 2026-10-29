package com.energy.system.service.impl;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.config.SaTokenConfigure;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.site.service.ISiteService;
import com.energy.system.dto.CurrentUserVO;
import com.energy.system.dto.LoginReq;
import com.energy.system.dto.LoginVO;
import com.energy.system.entity.SysUser;
import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.mapper.TenantModuleMapper;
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
    private final ISiteService siteService;
    private final TenantModuleMapper tenantModuleMapper;
    private final com.energy.system.mapper.SysRoleMapper sysRoleMapper;
    private final BCryptPasswordEncoder passwordEncoder;
    private final LoginRateLimiter loginRateLimiter;

    /**
     * 构造注入依赖。
     *
     * @param userMapper      用户 Mapper
     * @param userService     用户服务（取权限码）
     * @param siteService     站点服务（取可见站点集合）
     * @param tenantModuleMapper 租户模块 Mapper
     * @param passwordEncoder BCrypt 编码器
     * @param loginRateLimiter 登录限流器（防撞库）
     */
    public AuthServiceImpl(SysUserMapper userMapper,
                          ISysUserService userService,
                          ISiteService siteService,
                          TenantModuleMapper tenantModuleMapper,
                          com.energy.system.mapper.SysRoleMapper sysRoleMapper,
                          BCryptPasswordEncoder passwordEncoder,
                          LoginRateLimiter loginRateLimiter) {
        this.userMapper = userMapper;
        this.userService = userService;
        this.siteService = siteService;
        this.tenantModuleMapper = tenantModuleMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.loginRateLimiter = loginRateLimiter;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public LoginVO login(LoginReq req) {
        // 撞库防护：窗口内失败达阈值的账号直接拒绝，不再查库
        loginRateLimiter.checkBlocked(req.getUsername());
        LambdaQueryWrapper<SysUser> qw = new LambdaQueryWrapper<>();
        qw.eq(SysUser::getUsername, req.getUsername());
        SysUser user = userMapper.selectOne(qw);
        if (user == null || !passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            loginRateLimiter.recordFailure(req.getUsername());
            throw new BusinessException("用户名或密码错误");
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw new BusinessException("账号已停用，请联系管理员");
        }

        StpUtil.login(user.getId());
        // 登录成功，清除该账号的失败计数
        loginRateLimiter.reset(req.getUsername());

        // 可见站点集合：null=超管全部；非空集合=仅绑定站点。
        // 存入 Sa-Token 会话，供 TenantContextInterceptor 每请求恢复（跨请求可用）
        List<Long> visibleSiteIds = siteService.getVisibleSiteIds(user.getId());
        TenantContext.setTenantId(user.getTenantId());
        TenantContext.setUserId(user.getId());
        TenantContext.setVisibleSiteIds(
                visibleSiteIds == null ? null : new HashSet<>(visibleSiteIds));
        SaTokenConfigure.storeSession(user.getTenantId(),
                visibleSiteIds == null ? null : new HashSet<>(visibleSiteIds));

        Set<String> perms = userService.getPerms(user.getId());

        // 查询租户开通的功能模块（白标裁剪）
        LambdaQueryWrapper<TenantModule> moduleQw = new LambdaQueryWrapper<>();
        moduleQw.eq(TenantModule::getTenantId, user.getTenantId());
        moduleQw.eq(TenantModule::getEnabled, 1);
        moduleQw.orderByAsc(TenantModule::getSort);
        List<String> modules = tenantModuleMapper.selectList(moduleQw)
                .stream().map(TenantModule::getModuleCode).collect(Collectors.toList());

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
        return toCurrentUserVO(user);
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
        return vo;
    }
}
