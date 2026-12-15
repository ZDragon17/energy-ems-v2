package com.energy.site.service.impl;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.site.dto.SiteSaveReq;
import com.energy.site.dto.SiteVO;
import com.energy.site.entity.Site;
import com.energy.site.entity.UserSite;
import com.energy.site.mapper.SiteMapper;
import com.energy.site.mapper.UserSiteMapper;
import com.energy.site.service.ISiteService;
import com.energy.system.entity.SysUser;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysUserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 站点服务实现。
 *
 * <p>数据隔离：超管（username=admin 或 SUPER_ADMIN 角色）与租户管理员（admin 角色码）
 * 可见本租户全部站点；其余用户仅可见 user_site 中绑定的站点。非超管始终按会话租户隔离。</p>
 */
@Slf4j
@Service
public class SiteServiceImpl extends ServiceImpl<SiteMapper, Site> implements ISiteService {

    private final UserSiteMapper userSiteMapper;
    private final SysUserMapper sysUserMapper;
    private final SysRoleMapper sysRoleMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    /** 删除站点前关联配置清点用（按表直查，同 alert 域模式，避免新增模块依赖方向） */
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    /** 超管登录名 */
    private static final String ADMIN_USERNAME = "admin";

    /**
     * 构造注入绑定 Mapper 与用户 Mapper（用于识别超管）。
     *
     * @param userSiteMapper 用户站点绑定 Mapper
     * @param sysUserMapper  系统用户 Mapper
     * @param deviceInstanceMapper 设备实例 Mapper（删除站点前校验挂载设备）
     * @param jdbcTemplate 关联配置清点用（删除站点前核对活跃业务配置）
     */
    public SiteServiceImpl(UserSiteMapper userSiteMapper, SysUserMapper sysUserMapper, SysRoleMapper sysRoleMapper,
                           DeviceInstanceMapper deviceInstanceMapper,
                           org.springframework.jdbc.core.JdbcTemplate jdbcTemplate) {
        this.userSiteMapper = userSiteMapper;
        this.sysUserMapper = sysUserMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.deviceInstanceMapper = deviceInstanceMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<Long> getVisibleSiteIds(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            return List.of();
        }
        // 超管（username=admin 或 SUPER_ADMIN 角色）返回 null=全库可见（下游不过滤）
        if (ADMIN_USERNAME.equals(user.getUsername())) {
            return null;
        }
        List<String> roleCodes = sysRoleMapper.selectRoleCodesByUserId(userId);
        if (roleCodes.contains("SUPER_ADMIN")) {
            return null;
        }
        // 租户管理员（admin 角色码）：显式返回本租户全部站点 ID，而非 null——
        // 避免下游聚合服务把 null 当"超管不过滤"导致跨租户聚合幽灵数据
        //（首页收益/功率曲线、账单、收益报表等全部走 TenantContext.getVisibleSiteIds 过滤）
        if (roleCodes.contains("admin")) {
            Long tenantId = user.getTenantId() != null ? user.getTenantId() : TenantContext.getTenantId();
            if (tenantId == null) {
                return List.of();
            }
            LambdaQueryWrapper<Site> qw = new LambdaQueryWrapper<>();
            qw.eq(Site::getTenantId, tenantId);
            return baseMapper.selectList(qw).stream().map(Site::getId).toList();
        }
        LambdaQueryWrapper<UserSite> qw = new LambdaQueryWrapper<>();
        qw.eq(UserSite::getUserId, userId);
        List<Long> ids = new ArrayList<>();
        for (UserSite link : userSiteMapper.selectList(qw)) {
            ids.add(link.getSiteId());
        }
        return ids;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Page<SiteVO> pageVisibleSites(Long userId, int pageNum, int pageSize, String name, String type,
                                         Long tenantId) {
        LambdaQueryWrapper<Site> qw = new LambdaQueryWrapper<>();
        qw.like(StringUtils.hasText(name), Site::getName, name);
        qw.eq(StringUtils.hasText(type), Site::getType, type);
        // 非超管按当前会话租户隔离（租户管理员豁免 user_site 绑定后仍不可跨租户），tenantId 入参忽略
        if (!TenantContextHolder.isSuperAdmin()) {
            qw.eq(Site::getTenantId, TenantContext.getTenantId());
        } else {
            // 超管可按客户（租户）筛选：平台概览下钻到某客户的站点列表
            qw.eq(tenantId != null, Site::getTenantId, tenantId);
        }
        List<Long> visible = getVisibleSiteIds(userId);
        if (visible != null) {
            // null=管理员可见全部；空集合=什么都看不到（用不可能的 -1 兜底）
            qw.in(Site::getId, visible.isEmpty() ? List.of(-1L) : visible);
        }
        qw.orderByDesc(Site::getId);
        Page<Site> page = page(new Page<>(pageNum, pageSize), qw);
        Page<SiteVO> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toVO).toList());
        return result;
    }

    @Override
    public SiteVO getVisibleSite(Long id) {
        TenantContext.assertSiteVisible(id);
        Site site = getById(id);
        if (site == null || (!TenantContextHolder.isSuperAdmin()
                && !java.util.Objects.equals(site.getTenantId(), TenantContext.getTenantId()))) {
            throw new BusinessException(404, "站点不存在");
        }
        return toVO(site);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Long saveSite(SiteSaveReq req) {
        Site site = new Site();
        site.setId(req.getId());
        site.setName(req.getName() == null ? null : req.getName().trim());
        site.setType(req.getType());
        site.setAddress(req.getAddress());
        site.setCapacityKw(req.getCapacityKw());
        site.setTransformerKva(req.getTransformerKva());
        // 台账三字段：updateById 跳过 null，未传即保持原值，避免前端旧表单误抹已配置数据
        site.setInitialInvestment(req.getInitialInvestment());
        site.setPvCapacityKw(req.getPvCapacityKw());
        site.setStoragePowerKw(req.getStoragePowerKw());
        site.setStatus(req.getStatus());
        if (req.getId() == null) {
            // 新增时按当前会话租户归属（null 兜底 1，与全仓 currentTenantId 约定一致）
            Long tid = TenantContext.getTenantId();
            site.setTenantId(tid == null ? 1L : tid);
            if (site.getStatus() == null) {
                site.setStatus(1);
            }
            assertNameUnique(site.getTenantId(), site.getName(), null);
            try {
                baseMapper.insert(site);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // 复审 CC-01：并发/重复提交穿过应用层查重时由 uk_site_tenant_name 兜底，
                // 败者转 409 而非静默双建（V84 部分唯一索引）
                throw new BusinessException(409, "站点名称已存在（并发提交）: " + site.getName());
            }
            // 会话快照刷新：登录时快照的可见站点集合不含刚建的站点，租户管理员随后
            // 改/删自己刚建的站点会被 assertSiteVisible 403，直到重新登录
            refreshSessionSiteSnapshot(site.getId());
        } else {
            // 客户自助维护（双角色分离后站点写放开给 asset 积木）：改前校验站点可见性，
            // 防止越权改/删他人站点；超管（visibleSiteIds=null）不受限
            TenantContext.assertSiteVisible(req.getId());
            Site existing = baseMapper.selectById(req.getId());
            if (existing == null) {
                throw new BusinessException(404, "站点不存在");
            }
            assertNameUnique(existing.getTenantId(), site.getName(), req.getId());
            // status 为 null 时不复位：updateById 跳过 null，更新分支缺省置 1 会把
            // 已停用站点静默重新启用（与台账三字段「留空=保持原值」口径对齐）
            baseMapper.updateById(site);
        }
        return site.getId();
    }

    /**
     * 同租户站点名唯一：站点名是运营人员区分站点的唯一直观标识，重名会让账单、告警、
     * 排行里的站点无法分辨（0→1 走查实测：误重复提交产生两个同名站点）。
     */
    private void assertNameUnique(Long tenantId, String name, Long excludeId) {
        if (name == null || name.isEmpty()) {
            return;
        }
        LambdaQueryWrapper<Site> qw = new LambdaQueryWrapper<Site>()
                .eq(Site::getTenantId, tenantId)
                .eq(Site::getName, name);
        if (excludeId != null) {
            qw.ne(Site::getId, excludeId);
        }
        if (baseMapper.selectCount(qw) > 0) {
            throw new BusinessException(409, "站点名称已存在：" + name);
        }
    }

    /**
     * 重算当前用户可见站点集合并回写 Sa-Token 会话快照（登录后站点集合变更的刷新口）。
     * 超管快照本就缺键（缺键=不限站点），无需刷新。
     */
    private void refreshSessionSiteSnapshot(Long newSiteId) {
        Long userId = TenantContext.getUserId();
        if (userId == null || com.energy.common.context.TenantContextHolder.isSuperAdmin()) {
            return;
        }
        List<Long> visible = getVisibleSiteIds(userId);
        com.energy.common.context.TenantContextHolder.store(TenantContext.getTenantId(),
                visible == null ? null : new java.util.HashSet<>(visible));
        refreshOtherTenantAdminSessions(userId, newSiteId);
    }

    /**
     * 同租户其他租户管理员的会话快照同步：其可见集合是「登录时全租户站点」的快照，
     * 不刷新则新站点对他们不可见/不可改，直到重新登录。无会话的管理员跳过（下次登录现算）；
     * 会话缺键（超管形态）不写，避免把「不限站点」降成显式集合。
     */
    private void refreshOtherTenantAdminSessions(Long selfUserId, Long newSiteId) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            return;
        }
        for (Long adminId : sysUserMapper.selectTenantAdminIds(tenantId)) {
            if (adminId.equals(selfUserId)) {
                continue;
            }
            try {
                SaSession session = StpUtil.getSessionByLoginId(adminId, false);
                if (session == null || session.get(TenantContextHolder.SESSION_VISIBLE_SITES) == null) {
                    continue;
                }
                List<Long> visible = getVisibleSiteIds(adminId);
                if (visible == null) {
                    continue;
                }
                java.util.Set<Long> ids = new java.util.HashSet<>(visible);
                ids.add(newSiteId);
                session.set(TenantContextHolder.SESSION_VISIBLE_SITES, ids);
            } catch (Exception e) {
                // 站点已建成，快照同步失败只影响该管理员可见性（重登自愈），不回滚建站
                log.warn("同租户管理员站点快照刷新失败, adminId={}", adminId, e);
            }
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void deleteSite(Long id) {
        // 同 saveSite 更新分支：客户自助下的越权删除防线
        TenantContext.assertSiteVisible(id);
        // R112：站点下仍有在册设备（未软删）时拒绝删除，防止设备成孤儿（此前后端裸删）
        Long deviceCount = deviceInstanceMapper.selectCount(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSiteId, id));
        if (deviceCount != null && deviceCount > 0) {
            throw new BusinessException(409, "站点下仍有 " + deviceCount + " 台设备，请先移除设备后再删除站点");
        }
        // 复审 P1-10：删除侧与创建侧对称收口——建站后的活跃业务配置（电价方案/一次图/报表
        // 模板/充电定价/调度策略/VPP 签约/虚拟点位/用户绑定）不允许静默挂死站点。
        // 口径（复审回归修正）：只统计「活跃」行——软删表带 deleted=0，定价只看启用行，
        // 策略只看 active、签约只看 signed；已关闭工单与账单/收益等历史留档不阻断
        // （删除站点即下线，历史按 site_id 留档查询）。
        // 复审 PF-08：9 项清点合并为单条 UNION ALL（原逐表 10 次 COUNT）
        List<String> blockers = new ArrayList<>();
        String sql = """
                SELECT '电价方案' AS label, COUNT(*) AS cnt FROM tariff_scheme WHERE site_id = ? AND deleted = 0
                UNION ALL SELECT '一次接线图', COUNT(*) FROM one_line_diagram WHERE site_id = ? AND deleted = 0
                UNION ALL SELECT '报表模板', COUNT(*) FROM report_template WHERE site_id = ? AND deleted = 0
                UNION ALL SELECT '虚拟点位', COUNT(*) FROM computed_point WHERE site_id = ? AND deleted = 0
                UNION ALL SELECT '充电定价', COUNT(*) FROM evcs_pricing WHERE site_id = ? AND enabled = 1 AND deleted = 0
                UNION ALL SELECT '调度策略', COUNT(*) FROM dispatch_strategy WHERE site_id = ? AND status = 'active'
                UNION ALL SELECT 'VPP 签约', COUNT(*) FROM vpp_signing WHERE site_id = ? AND status = 'signed'
                UNION ALL SELECT '用户绑定', COUNT(*) FROM user_site WHERE site_id = ?
                UNION ALL SELECT '未关闭工单', COUNT(*) FROM work_order WHERE site_id = ? AND status <> 'closed'
                """;
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql, id, id, id, id, id, id, id, id, id)) {
            long cnt = ((Number) row.get("cnt")).longValue();
            if (cnt > 0) {
                blockers.add(row.get("label") + " " + cnt + " 条");
            }
        }
        if (!blockers.isEmpty()) {
            throw new BusinessException(409, "站点删除被以下关联数据阻止，请先处理: "
                    + String.join("、", blockers));
        }
        baseMapper.deleteById(id);
    }

    /**
     * 实体转 VO。
     *
     * @param site 站点实体
     * @return VO
     */
    private SiteVO toVO(Site site) {
        SiteVO vo = new SiteVO();
        vo.setId(site.getId());
        vo.setTenantId(site.getTenantId());
        vo.setName(site.getName());
        vo.setType(site.getType());
        vo.setAddress(site.getAddress());
        vo.setCapacityKw(site.getCapacityKw());
        vo.setTransformerKva(site.getTransformerKva());
        vo.setInitialInvestment(site.getInitialInvestment());
        vo.setPvCapacityKw(site.getPvCapacityKw());
        vo.setStoragePowerKw(site.getStoragePowerKw());
        vo.setStatus(site.getStatus());
        vo.setCreateTime(site.getCreateTime());
        return vo;
    }
}
