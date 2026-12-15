package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.system.dto.MenuVO;
import com.energy.system.entity.SysMenu;
import com.energy.system.entity.SysRoleMenu;
import com.energy.system.entity.SysUser;
import com.energy.system.entity.SysUserRole;
import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.SysMenuMapper;
import com.energy.system.mapper.SysRoleMenuMapper;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.mapper.SysUserRoleMapper;
import com.energy.system.mapper.TenantModuleMapper;
import com.energy.system.service.ISysMenuService;
import com.energy.system.service.ModuleCatalog;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 菜单服务实现。
 */
@Service
public class SysMenuServiceImpl extends ServiceImpl<SysMenuMapper, SysMenu> implements ISysMenuService {

    private final SysUserRoleMapper userRoleMapper;
    private final SysRoleMenuMapper roleMenuMapper;
    private final TenantModuleMapper tenantModuleMapper;
    private final SysUserMapper userMapper;

    public SysMenuServiceImpl(SysUserRoleMapper userRoleMapper,
                              SysRoleMenuMapper roleMenuMapper,
                              TenantModuleMapper tenantModuleMapper,
                              SysUserMapper userMapper) {
        this.userRoleMapper = userRoleMapper;
        this.roleMenuMapper = roleMenuMapper;
        this.tenantModuleMapper = tenantModuleMapper;
        this.userMapper = userMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<MenuVO> tree() {
        LambdaQueryWrapper<SysMenu> qw = new LambdaQueryWrapper<>();
        qw.orderByAsc(SysMenu::getSort);
        List<SysMenu> menus = baseMapper.selectList(qw);

        Map<Long, MenuVO> nodeMap = new HashMap<>();
        List<MenuVO> roots = new ArrayList<>();
        for (SysMenu m : menus) {
            nodeMap.put(m.getId(), toVO(m));
        }
        for (SysMenu m : menus) {
            MenuVO node = nodeMap.get(m.getId());
            Long pid = m.getParentId() == null ? 0L : m.getParentId();
            if (pid == 0L || !nodeMap.containsKey(pid)) {
                roots.add(node);
            } else {
                nodeMap.get(pid).getChildren().add(node);
            }
        }
        sortTree(roots);
        return roots;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public MenuVO create(SysMenu menu) {
        if (menu.getParentId() == null) {
            menu.setParentId(0L);
        }
        if (menu.getParentId() != 0L && baseMapper.selectById(menu.getParentId()) == null) {
            throw new BusinessException(404, "父菜单不存在");
        }
        if (menu.getType() == null || !(menu.getType().equals("M") || menu.getType().equals("C")
                || menu.getType().equals("F"))) {
            throw new BusinessException("菜单类型须为 M（目录）/C（菜单）/F（按钮）");
        }
        if (menu.getName() == null || menu.getName().isBlank()) {
            throw new BusinessException("菜单名称不能为空");
        }
        if ("C".equals(menu.getType())) {
            if (menu.getPath() == null || menu.getPath().isBlank()) {
                throw new BusinessException("C 菜单必须填写路由路径");
            }
            assertPathUnique(menu.getPath(), null);
            assertModuleRegistered(menu.getPath());
        }
        baseMapper.insert(menu);
        return toVO(baseMapper.selectById(menu.getId()));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public MenuVO update(SysMenu menu) {
        SysMenu db = baseMapper.selectById(menu.getId());
        if (db == null) {
            throw new BusinessException(404, "菜单不存在");
        }
        // 终态判断（R146b 实证绕过）：此前只在「原类型=C 且改了 path」时守卫，
        // M→C 类型翻转 + 未登记 path 会绕过 ModuleCatalog 登记检查直接入库。
        // 修正为按「保存后的终态」判断：终态是 C（无论新建还是翻转）就必须登记。
        String finalType = menu.getType() != null ? menu.getType() : db.getType();
        String finalPath = menu.getPath() != null ? menu.getPath() : db.getPath();
        if ("C".equals(finalType)) {
            if (menu.getPath() != null && !menu.getPath().equals(db.getPath())) {
                assertPathUnique(menu.getPath(), db.getId());
            }
            assertModuleRegistered(finalPath);
        }
        baseMapper.updateById(menu);
        return toVO(baseMapper.selectById(menu.getId()));
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void deleteMenu(Long id) {
        SysMenu db = baseMapper.selectById(id);
        if (db == null) {
            return;
        }
        LambdaQueryWrapper<SysMenu> childrenQw = new LambdaQueryWrapper<>();
        childrenQw.eq(SysMenu::getParentId, id);
        if (baseMapper.selectCount(childrenQw) > 0) {
            throw new BusinessException("请先删除子菜单");
        }
        roleMenuMapper.delete(new LambdaQueryWrapper<SysRoleMenu>()
                .eq(SysRoleMenu::getMenuId, id));
        baseMapper.deleteById(id);
    }

    private void assertPathUnique(String path, Long excludeId) {
        LambdaQueryWrapper<SysMenu> qw = new LambdaQueryWrapper<>();
        qw.eq(SysMenu::getPath, path);
        if (excludeId != null) {
            qw.ne(SysMenu::getId, excludeId);
        }
        if (baseMapper.selectCount(qw) > 0) {
            throw new BusinessException("菜单路径已存在: " + path);
        }
    }

    private void assertModuleRegistered(String path) {
        if (ModuleCatalog.moduleOf(path).isEmpty()) {
            throw new BusinessException("菜单路径未登记到功能模块（ModuleCatalog.menuPaths/menuPrefixes），请先在代码中登记");
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<String> visibleMenuPaths(Long userId, Long tenantId) {
        // 无有效模块时不下发可访问路径，与模块拦截器的拒绝口径一致。
        LambdaQueryWrapper<TenantModule> tmQw = new LambdaQueryWrapper<>();
        tmQw.eq(TenantModule::getTenantId, tenantId).eq(TenantModule::getEnabled, 1)
                .and(w -> w.isNull(TenantModule::getExpiresAt)
                        .or().gt(TenantModule::getExpiresAt, LocalDateTime.now()));
        List<String> modules = tenantModuleMapper.selectList(tmQw)
                .stream().map(TenantModule::getModuleCode).toList();

        // 双角色后台分离：管理面路径（/admin/*、/system/*、/wizard/*、/platform）非超管整块剔除——
        // 与拦截器纯平台门 / modules 快照三层一致。按路径前缀而非积木码判定：
        // /admin/dashboard-designer 归 bigscreen 积木（商业归属），但页面属平台配置面。
        boolean superAdmin = TenantContextHolder.isSuperAdmin();
        // 租户管理员专属面（orgAdmin 判定）：组织管理（/org/*）与虚拟电表配置页（/compute/points）——
        // 仅租户管理员（admin 角色码）与超管可见。普通用户即便「无角色绑定继承业务侧全量」
        // 也不下发这些管理入口（所见即所得：看不到=不能用，与后端 admin 角色门一致，
        // 避免菜单可见而页面/接口 403 的割裂）
        boolean orgAdmin = superAdmin || TenantContextHolder.isAdmin();

        // 2) 用户级菜单覆盖优先：用户自定义 menu_ids 非空 = 以其为准（覆盖角色菜单并集）；
        //    空/NULL = 继承角色已分配的 C 菜单路径（多角色取并集）
        LambdaQueryWrapper<SysUserRole> urQw = new LambdaQueryWrapper<>();
        urQw.eq(SysUserRole::getUserId, userId);
        List<Long> roleIds = userRoleMapper.selectList(urQw)
                .stream().map(SysUserRole::getRoleId).distinct().toList();
        Set<String> assigned = new HashSet<>();
        boolean hasAssignment = false;
        List<Long> userMenuIds = parseUserMenuIds(userMapper.selectById(userId));
        if (userMenuIds != null && !userMenuIds.isEmpty()) {
            LambdaQueryWrapper<SysMenu> umQw = new LambdaQueryWrapper<>();
            umQw.in(SysMenu::getId, userMenuIds).eq(SysMenu::getType, "C");
            for (SysMenu m : baseMapper.selectList(umQw)) {
                if (m.getPath() != null) {
                    assigned.add(m.getPath());
                }
            }
            hasAssignment = !assigned.isEmpty();
        } else if (!roleIds.isEmpty()) {
            LambdaQueryWrapper<SysRoleMenu> rmQw = new LambdaQueryWrapper<>();
            rmQw.in(SysRoleMenu::getRoleId, roleIds);
            List<Long> menuIds = roleMenuMapper.selectList(rmQw)
                    .stream().map(SysRoleMenu::getMenuId).distinct().toList();
            if (!menuIds.isEmpty()) {
                hasAssignment = true;
                LambdaQueryWrapper<SysMenu> mQw = new LambdaQueryWrapper<>();
                mQw.in(SysMenu::getId, menuIds).eq(SysMenu::getType, "C");
                for (SysMenu m : baseMapper.selectList(mQw)) {
                    if (m.getPath() != null) {
                        assigned.add(m.getPath());
                    }
                }
            }
        }

        // 3) 全量 C 菜单中落在租户模块内的路径（继承口径 = 模块全量）。
        LambdaQueryWrapper<SysMenu> allQw = new LambdaQueryWrapper<>();
        allQw.eq(SysMenu::getType, "C");
        List<String> result = new ArrayList<>();
        for (SysMenu m : baseMapper.selectList(allQw)) {
            // 管理面路径：非超管一律不下发（平台配置面）
            if (!superAdmin && isPlatformSide(m.getPath())) {
                continue;
            }
            // 大屏设计器（V64 起为订阅租户的管理页）：超管侧栏不下发——
            // 它编辑的是「当前租户」的大屏数据，平台侧没有自己的业务大屏，
            // 侧栏持有入口违反所见即所得；超管支持场景走深链（路由 canAccess
            // 超管旁路 + bigscreen 模块门均保留，菜单不下发≠不可达）。
            // 租户视角不在此剔除：订阅租户的管理员经角色菜单绑定正常下发
            //（普通用户不可见并入下方管理员专属面判定）。
            if (superAdmin && "/bigscreen/designer".equals(m.getPath())) {
                continue;
            }
            // 租户管理员专属面：非管理员（普通用户）不下发组织管理（/org/*）、
            // 虚拟电表配置页（/compute/points）与大屏设计器（/bigscreen/designer）
            if (!orgAdmin && m.getPath() != null
                    && (m.getPath().startsWith("/org/") || "/compute/points".equals(m.getPath())
                        || "/bigscreen/designer".equals(m.getPath()))) {
                continue;
            }
            if (!moduleOf(m.getPath()).map(modules::contains).orElse(false)) {
                continue;
            }
            // 兼容规则：超管不受角色菜单分配裁剪（平台所有者须见全量平台面，
            // 平台运营回归后 用户/角色/菜单 管理入口不能被某次角色分配锁死）；
            // 非超管：角色从未分配过菜单 = 继承租户模块全量；否则按交集裁剪
            if (superAdmin || !hasAssignment || assigned.contains(m.getPath())) {
                result.add(m.getPath());
            }
        }
        // 派生运行态入口 /bigscreen（P1 闭环：已购大屏租户此前按钮可见但守卫必拒）。
        // 无 sys_menu C 节点（本轮不写菜单迁移），从既有授权关系派生，不放宽任何全局守卫：
        // ① 租户模块天花板：开通且未过期的 bigscreen 才派生（过期=模块集合已剔除，自然不派生，
        //    与第 1 步「过期视为未开通」同口径；吊销 enabled=0 同理）；
        // ② 角色菜单约束：从未分配过菜单 = 继承模块全量 → 派生；有明确分配时仅当分配含
        //    /bigscreen 或设计器锚点（/bigscreen/designer，V64 起的租户侧设计器；历史锚点
        //    /admin/dashboard-designer 同一能力）→ 派生，用户级 menuIds 覆盖优先；
        // 超管不派生运行态入口，设计器深链仍作为平台支持入口。
        if (!superAdmin && modules.contains("bigscreen")
                && (!hasAssignment || assigned.contains("/bigscreen")
                        || assigned.contains("/bigscreen/designer")
                        || assigned.contains("/admin/dashboard-designer"))) {
            result.add("/bigscreen");
        }
        return result;
    }

    /** 平台管理面路径：系统管理组（/admin、/system 前缀）、接入向导与平台概览/客户管理（/platform 前缀） */
    private static boolean isPlatformSide(String path) {
        if (path == null) {
            return false;
        }
        return path.startsWith("/platform") || path.startsWith("/admin/")
                || path.startsWith("/system/") || path.startsWith("/wizard/");
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<MenuVO> visibleMenuTree(Long userId, Long tenantId) {
        Set<String> visible = new HashSet<>(visibleMenuPaths(userId, tenantId));
        LambdaQueryWrapper<SysMenu> qw = new LambdaQueryWrapper<>();
        qw.in(SysMenu::getType, "M", "C").orderByAsc(SysMenu::getSort);
        List<SysMenu> menus = baseMapper.selectList(qw);

        // 过期模块锁定路径集（2026-11-05 方案 A）：租户曾开通（enabled=1）但已过期（expires_at<=now）
        // 的模块，其菜单保留显示并标记锁定（锁图标+不可点击）——区别于「未开通=不下发」；
        // 与 TenantModuleProviderImpl.expiredModules 同口径，运营过期立即对已登录用户生效（无 TTL 缓冲）。
        Set<String> lockedPaths = new HashSet<>();
        LambdaQueryWrapper<TenantModule> expQw = new LambdaQueryWrapper<>();
        expQw.eq(TenantModule::getTenantId, tenantId)
                .eq(TenantModule::getEnabled, 1)
                .isNotNull(TenantModule::getExpiresAt)
                .le(TenantModule::getExpiresAt, LocalDateTime.now());
        for (TenantModule tm : tenantModuleMapper.selectList(expQw)) {
            ModuleCatalog.byCode(tm.getModuleCode()).ifPresent(def -> {
                lockedPaths.addAll(def.menuPaths());
                for (SysMenu m2 : menus) {
                    if ("C".equals(m2.getType()) && m2.getPath() != null) {
                        boolean prefixHit = def.menuPrefixes().stream().anyMatch(p ->
                                m2.getPath().equals(p) || m2.getPath().startsWith(p + "/"));
                        if (prefixHit) {
                            lockedPaths.add(m2.getPath());
                        }
                    }
                }
            });
        }

        // C 节点按可见路径集入选；M 目录只在其确有可见后代时保留——
        // 从可见 C 沿父链向上补祖先（add 返回 false = 祖先已在集内，可提前停）
        // 可见集与锁定集均空 = 无任何菜单可渲染，直接返回（锁定菜单在极端全过期场景仍须显示）
        if (visible.isEmpty() && lockedPaths.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> parentOf = new HashMap<>();
        for (SysMenu m : menus) {
            parentOf.put(m.getId(), m.getParentId() == null ? 0L : m.getParentId());
        }
        Set<Long> visibleIds = new HashSet<>();
        for (SysMenu m : menus) {
            if (!("C".equals(m.getType()) && m.getPath() != null
                    && (visible.contains(m.getPath()) || lockedPaths.contains(m.getPath())))) {
                continue;
            }
            visibleIds.add(m.getId());
            Long pid = parentOf.get(m.getId());
            while (pid != null && pid != 0L && visibleIds.add(pid)) {
                pid = parentOf.get(pid);
            }
        }

        // 平台超管菜单面：只剔除对平台侧无意义的两个入口，其余分组全部下发——
        // · 组织管理目录（/org-group）：租户侧组织自助入口（/org/** 按会话租户分流）；
        // · 首页概览（/dashboard）：租户业务首页，超管落地页是平台概览。
        // 按路径而非菜单 id 判定：分组可随菜单迁移调整（V102 任务分组），不会因 id 漂移整组丢失。
        // 业务分组（站点与设备/运行监控/收益与账单…）保留：超管下钻租户业务时侧栏可见，
        // 不再出现「页面能打开、侧栏无入口、面包屑断根」的死胡同（UX-OVERHAUL 问题 U1-03）。
        // 扁平 visibleMenuPaths 同样全量，两口径一致。
        if (TenantContextHolder.isSuperAdmin()) {
            Map<Long, SysMenu> byId = new HashMap<>();
            for (SysMenu m : menus) {
                byId.put(m.getId(), m);
            }
            // 命中剔除路径的节点连同其整棵子树一并剔除：只摘父目录会留下「父节点被剪掉」
            // 的孤儿，渲染时被当作根节点挂到侧栏顶层（MeMenuTreeIT 断言的正是这一点）。
            // 路径匹配口径：/dashboard 只匹配 C 页面——V20 里「首页」目录(id=1, type=M)与
            // 「首页概览」页(id=11, type=C)共用 path=/dashboard，若不区分类型会把目录一起摘掉，
            // 其子节点（平台概览）随之变成孤儿根节点；/org-group 是目录本身，整组剔除。
            Set<Long> pruned = new HashSet<>();
            for (SysMenu m : menus) {
                boolean orgGroup = "/org-group".equals(m.getPath());
                boolean tenantHome = "C".equals(m.getType()) && "/dashboard".equals(m.getPath());
                if (orgGroup || tenantHome) {
                    pruned.add(m.getId());
                }
            }
            if (!pruned.isEmpty()) {
                boolean changed;
                do {
                    changed = false;
                    for (SysMenu m : menus) {
                        Long pid = m.getParentId() == null ? 0L : m.getParentId();
                        if (pruned.contains(pid) && pruned.add(m.getId())) {
                            changed = true;
                        }
                    }
                } while (changed);
                visibleIds.removeAll(pruned);
            }
        }

        Map<Long, MenuVO> nodeMap = new HashMap<>();
        for (SysMenu m : menus) {
            if (visibleIds.contains(m.getId())) {
                MenuVO vo = toVO(m);
                if ("C".equals(m.getType()) && m.getPath() != null && lockedPaths.contains(m.getPath())) {
                    vo.setLocked(Boolean.TRUE);
                }
                nodeMap.put(m.getId(), vo);
            }
        }
        List<MenuVO> roots = new ArrayList<>();
        for (SysMenu m : menus) {
            if (!visibleIds.contains(m.getId())) {
                continue;
            }
            MenuVO node = nodeMap.get(m.getId());
            Long pid = m.getParentId() == null ? 0L : m.getParentId();
            if (pid == 0L || !nodeMap.containsKey(pid)) {
                roots.add(node);
            } else {
                nodeMap.get(pid).getChildren().add(node);
            }
        }
        sortTree(roots);
        return roots;
    }

    /**
     * 解析用户级菜单覆盖：sys_user.menu_ids 逗号串 → 菜单ID列表（忽略脏段）。
     *
     * @param user 用户实体（可能为 null）
     * @return 菜单ID列表；NULL/空 = 继承角色菜单
     */
    private static List<Long> parseUserMenuIds(SysUser user) {
        if (user == null || !StringUtils.hasText(user.getMenuIds())) {
            return null;
        }
        return Arrays.stream(user.getMenuIds().split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(s -> {
                    try {
                        return Long.parseLong(s);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                })
                .filter(java.util.Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * 菜单路径 → 功能模块码：委托 {@link ModuleCatalog#moduleOf}（单一注册表，根治双表漂移——
     * 异构复审 P2-5）。新增积木在 ModuleCatalog 登记后此处自动生效。
     *
     * @param path 菜单页路径
     * @return 模块码；未登记返回 empty（新增积木漏登记会被 ModulePathRegistryTest 拦下）
     */
    static Optional<String> moduleOf(String path) {
        return ModuleCatalog.moduleOf(path);
    }

    /**
     * 递归排序树节点（按 sort 升序）。
     *
     * @param nodes 节点列表
     */
    private void sortTree(List<MenuVO> nodes) {
        nodes.sort(Comparator.comparing(MenuVO::getSort, Comparator.nullsLast(Comparator.naturalOrder())));
        nodes.forEach(n -> sortTree(n.getChildren()));
    }

    /**
     * 实体转 VO。
     *
     * @param m 菜单实体
     * @return VO
     */
    private MenuVO toVO(SysMenu m) {
        MenuVO vo = new MenuVO();
        vo.setId(m.getId());
        vo.setParentId(m.getParentId());
        vo.setName(m.getName());
        vo.setType(m.getType());
        vo.setPath(m.getPath());
        vo.setComponent(m.getComponent());
        vo.setPerm(m.getPerm());
        vo.setIcon(m.getIcon());
        vo.setSort(m.getSort());
        return vo;
    }
}
