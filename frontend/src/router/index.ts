import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'
import type { MenuNode } from '@/api/role'

declare module 'vue-router' {
  interface RouteMeta {
    /** 详情页所属的列表页：侧栏高亮 + 面包屑上级（可点返回） */
    parent?: { title: string; path: string }
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/Login.vue'),
    meta: { public: true, title: '登录' }
  },
  {
    path: '/bigscreen',
    name: 'BigScreen',
    component: () => import('@/views/bigscreen/BigScreen.vue'),
    // 不标 public：大屏调用的 /dashboard、/revenue、/alert 接口后端均要求登录，
    // 标 public 会让匿名访客先看到空壳再被 401 踢走；走守卫可登录后回跳
    // module 门：bigscreen 为 PREMIUM 积木，未开通租户按守卫拦截（API 另有后端拦截器兜底）
    meta: { module: 'bigscreen', title: '数据大屏' }
  },
  {
    path: '/',
    name: 'Layout',
    component: () => import('@/layouts/BasicLayout.vue'),
    redirect: () => homeRoute(useUserStore()),
    children: [
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: () => import('@/views/dashboard/Index.vue'),
        meta: { module: 'dashboard', title: '首页概览', icon: 'Odometer', keepAlive: true }
      },
      {
        path: 'platform',
        name: 'PlatformOverview',
        component: () => import('@/views/platform/Overview.vue'),
        // superOnly：平台运营概览仅超管（后端 @SaCheckRole SUPER_ADMIN 兜底）；
        // admin 角色码的租户管理员不属于平台方（双角色后台分离）
        meta: { module: 'admin', title: '平台概览', icon: 'Grid', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        // 客户管理/开通向导（平台方计费与客户开通全流程；仅超管）
        path: 'platform/tenants',
        name: 'PlatformTenants',
        component: () => import('@/views/platform/Tenants.vue'),
        meta: { module: 'admin', title: '客户管理', icon: 'Shop', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        path: 'strategy/energy-storage',
        name: 'EnergyStorageStrategy',
        component: () => import('@/views/strategy/EnergyStorageStrategy.vue'),
        meta: { module: 'storage', title: '储能策略', icon: 'Histogram', roles: ['admin'] }
      },
      {
        path: 'energy/analysis',
        name: 'EnergyAnalysis',
        component: () => import('@/views/energy/Analysis.vue'),
        meta: { module: 'energy', title: '能耗分析', icon: 'TrendCharts', keepAlive: true }
      },
      {
        path: 'revenue/report',
        name: 'RevenueReport',
        component: () => import('@/views/revenue/Report.vue'),
        meta: { module: 'revenue', title: '收益报表', icon: 'Money', keepAlive: true }
      },
      {
        // 虚拟电表（compute 积木，PREMIUM）：站点虚拟点位管理，配置属后台管理（限 admin）
        path: 'compute/points',
        name: 'ComputePoints',
        component: () => import('@/views/compute/Points.vue'),
        meta: { module: 'compute', title: '虚拟电表', icon: 'Coin', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'alert/center',
        name: 'AlertCenter',
        component: () => import('@/views/alert/Center.vue'),
        meta: { module: 'alert', title: '告警中心', icon: 'Bell', keepAlive: true }
      },
      {
        path: 'workorders',
        name: 'WorkOrders',
        component: () => import('@/views/workorder/List.vue'),
        meta: { module: 'workorder', title: '运维工单', icon: 'Tickets', keepAlive: true }
      },
      {
        // 资产自助（asset 积木）：站点/设备是客户自有资产，客户租户自助维护（双角色分离）
        path: 'asset/sites',
        name: 'AssetSites',
        component: () => import('@/views/admin/Sites.vue'),
        meta: { module: 'asset', title: '站点管理', icon: 'OfficeBuilding', keepAlive: true }
      },
      {
        path: 'asset/devices',
        name: 'AssetDevices',
        component: () => import('@/views/admin/Devices.vue'),
        meta: { module: 'asset', title: '设备管理', icon: 'Monitor', keepAlive: true }
      },
      {
        path: 'admin/licenses',
        name: 'AdminLicenses',
        component: () => import('@/views/admin/Licenses.vue'),
        // superOnly：后端 /api/tenants 仅超管；menuPaths 未就绪窗口期租户管理员进入会得到 403 死页
        meta: { module: 'admin', title: '模块授权', icon: 'Key', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        path: 'admin/users',
        name: 'AdminUsers',
        component: () => import('@/views/admin/Users.vue'),
        meta: { module: 'admin', title: '用户管理', icon: 'User', roles: ['admin'], keepAlive: true }
      },
      {
        // 平台侧角色管理（平台运营账号角色；isOrg=false 走 /system/roles）
        path: 'admin/roles',
        name: 'AdminRoles',
        component: () => import('@/views/admin/Roles.vue'),
        meta: { module: 'admin', title: '角色管理', icon: 'Key', roles: ['admin'], keepAlive: true }
      },
      {
        // 平台侧菜单管理（菜单树 + 维护，仅超管；新增 C 菜单路径须已登记功能模块）
        path: 'admin/menus',
        name: 'AdminMenus',
        component: () => import('@/views/admin/MenuManage.vue'),
        meta: { module: 'admin', title: '菜单管理', icon: 'Menu', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        // 平台告警规则模板库（平台维护，客户在告警规则页参考 + 一键引用）
        path: 'admin/alert-templates',
        name: 'AdminAlertTemplates',
        component: () => import('@/views/admin/AlertRuleTemplates.vue'),
        meta: { module: 'admin', title: '告警规则模板', icon: 'Bell', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        // 平台电价方案模板库（平台维护：模板 CRUD + 费率明细；客户在电价方案页参考并一键引用）
        path: 'admin/tariff-templates',
        name: 'AdminTariffTemplates',
        component: () => import('@/views/admin/TariffTemplates.vue'),
        meta: { module: 'admin', title: '电价方案模板', icon: 'Money', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        path: 'admin/operation-logs',
        name: 'AdminOperationLogs',
        component: () => import('@/views/admin/OperationLogs.vue'),
        meta: { module: 'admin', title: '操作日志', icon: 'Document', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'admin/products',
        name: 'AdminProducts',
        component: () => import('@/views/admin/Products.vue'),
        meta: { module: 'admin', title: '产品物模型', icon: 'Cpu', roles: ['admin'], keepAlive: true }
      },
      {
        // OCPP 2.0.1 充电桩：绑定 / 密钥 / 远程命令 / 事务与回执
        // 复审 M-11：V93 菜单仅绑 role_id=1，平台面对非超管剔除 /admin/ 前缀；后端 API 亦
        // 收敛为仅 SUPER_ADMIN，故加 superOnly 让「可见菜单 = 可调用 API = 平台超管」一致。
        path: 'admin/ocpp',
        name: 'AdminOcppChargers',
        component: () => import('@/views/admin/OcppChargers.vue'),
        meta: { module: 'admin', title: '充电桩管理', icon: 'ChargingStation', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        path: 'admin/enterprise-models',
        name: 'AdminEnterpriseModels',
        component: () => import('@/views/admin/EnterpriseModels.vue'),
        meta: { module: 'admin', title: '企业领域模型', icon: 'Connection', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        path: 'admin/domain-capabilities',
        name: 'AdminDomainCapabilities',
        component: () => import('@/views/admin/DomainCapabilities.vue'),
        meta: { module: 'admin', title: '领域能力引擎', icon: 'Operation', roles: ['admin'], superOnly: true, keepAlive: true }
      },
      {
        // 产品目录上游维度（V65）：设备类型 + 厂商品牌共享目录维护面（写仅超管）
        path: 'admin/device-types',
        name: 'AdminDeviceTypes',
        component: () => import('@/views/admin/DeviceTypes.vue'),
        meta: { module: 'admin', title: '设备类型', icon: 'Grid', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'admin/manufacturers',
        name: 'AdminManufacturers',
        component: () => import('@/views/admin/Manufacturers.vue'),
        meta: { module: 'admin', title: '厂商品牌', icon: 'OfficeBuilding', roles: ['admin'], keepAlive: true }
      },
      {
        // 告警规则随告警中心归 alert 积木（客户自己的告警配置）
        path: 'alert/rules',
        name: 'AlertRules',
        component: () => import('@/views/admin/AlertRules.vue'),
        meta: { module: 'alert', title: '告警规则', icon: 'Bell', keepAlive: true }
      },
      {
        // 组织管理（客户侧用户/角色自助，双角色各自管理）：复用管理页组件，
        // 后端 /api/org/** 服务层按会话租户分流（非超管仅本租户）
        path: 'org/users',
        name: 'OrgUsers',
        component: () => import('@/views/admin/Users.vue'),
        meta: { module: 'asset', title: '用户管理', icon: 'User', keepAlive: true }
      },
      {
        path: 'org/roles',
        name: 'OrgRoles',
        component: () => import('@/views/admin/Roles.vue'),
        meta: { module: 'asset', title: '角色管理', icon: 'Key', keepAlive: true }
      },
      {
        // 用户-站点绑定（客户侧自服务）：复用 UserSites.vue，用户下拉/绑定接口走 org 域
        path: 'org/user-sites',
        name: 'OrgUserSites',
        component: () => import('@/views/admin/UserSites.vue'),
        meta: { module: 'asset', title: '用户站点绑定', icon: 'Connection', keepAlive: true }
      },
      {
        // 电价方案绑定站点（客户自己的计费配置）——随资产自助下放客户
        path: 'asset/tariff',
        name: 'AssetTariffSchemes',
        component: () => import('@/views/admin/TariffSchemes.vue'),
        meta: { module: 'asset', title: '电价方案', icon: 'Coin', keepAlive: true }
      },
      {
        path: 'reports',
        name: 'ReportCenter',
        component: () => import('@/views/report/Custom.vue'),
        meta: { module: 'reports', title: '报表中心', icon: 'DataAnalysis', keepAlive: true }
      },
      {
        path: 'carbon',
        name: 'CarbonReport',
        component: () => import('@/views/carbon/Report.vue'),
        meta: { module: 'carbon', title: '能碳报表', icon: 'Sunny', keepAlive: true }
      },
      {
        path: 'demand',
        name: 'DemandAnalysis',
        component: () => import('@/views/demand/Analysis.vue'),
        meta: { module: 'demand', title: '需量分析', icon: 'Histogram', keepAlive: true }
      },
      {
        path: 'oneline',
        name: 'OneLineDesigner',
        component: () => import('@/views/oneline/Designer.vue'),
        meta: { module: 'oneline', title: '一次图设计器', icon: 'Share', roles: ['admin'] }
      },
      {
        path: 'oneline-view',
        name: 'OneLineRuntime',
        component: () => import('@/views/oneline/RuntimeView.vue'),
        meta: { module: 'oneline', title: '一次图运行', icon: 'Connection', keepAlive: true }
      },
      {
        // 大屏设计器（V64 起划归订阅租户的管理页：编辑本租户大屏数据；
        // 菜单挂首页组=COMMON 区，任何场景可见；平台超管经深链支持，侧栏不再持有入口）
        path: 'bigscreen/designer',
        name: 'DashboardDesigner',
        component: () => import('@/views/dashboard/Designer.vue'),
        meta: { module: 'bigscreen', title: '大屏设计器', icon: 'Grid', roles: ['admin'] }
      },
      {
        // 旧深链兼容（V64 前的路径）：重定向到新路径
        path: 'admin/dashboard-designer',
        name: 'DashboardDesignerLegacy',
        redirect: { path: '/bigscreen/designer' }
      },
      {
        path: 'devices/:id',
        name: 'DeviceDetail',
        component: () => import('@/views/device/DeviceDetail.vue'),
        meta: { title: '设备详情', parent: { title: '设备管理', path: '/asset/devices' } }
      },
      {
        // 站点详情：站点是「租户 → 站点 → 设备 → 数据」层级的枢纽页（设备/告警/收益在此汇合）
        path: 'sites/:id',
        name: 'SiteDetail',
        component: () => import('@/views/site/Detail.vue'),
        meta: { title: '站点详情', parent: { title: '站点管理', path: '/asset/sites' } }
      },
      {
        // 账单与月结（原「收益报表」第 4 个页签）：月结是要按期完成的任务，提升为独立页面
        path: 'billing/monthly',
        name: 'BillingMonthly',
        component: () => import('@/views/billing/Monthly.vue'),
        meta: { module: 'revenue', title: '账单与月结', icon: 'Tickets', keepAlive: true }
      },
      {
        path: 'evcs/dashboard',
        name: 'EvcsDashboard',
        component: () => import('@/views/evcs/EvcsDashboard.vue'),
        meta: { module: 'evcs', title: '光储充概览', icon: 'Odometer', keepAlive: true }
      },
      {
        path: 'evcs/chargers',
        name: 'ChargerMonitor',
        component: () => import('@/views/evcs/ChargerMonitor.vue'),
        meta: { module: 'evcs', title: '充电桩监控', icon: 'Odometer', keepAlive: true }
      },
      {
        path: 'evcs/storage',
        name: 'StorageMgmt',
        component: () => import('@/views/evcs/StorageMgmt.vue'),
        meta: { module: 'evcs', title: '储能管理', icon: 'Histogram', keepAlive: true }
      },
      {
        path: 'evcs/revenue',
        name: 'EvcsRevenue',
        component: () => import('@/views/evcs/EvcsRevenue.vue'),
        meta: { module: 'evcs', title: '光储充营收', icon: 'Money', keepAlive: true }
      },
      {
        path: 'asset/wizard',
        name: 'DeviceWizard',
        component: () => import('@/views/wizard/DeviceWizard.vue'),
        meta: { module: 'asset', title: '设备接入向导', icon: 'Aim' }
      },
      {
        path: 'vpp/signing',
        name: 'VppSigning',
        component: () => import('@/views/vpp/Signing.vue'),
        meta: { module: 'vpp', title: '签约管理', icon: 'Document', keepAlive: true }
      },
      {
        path: 'vpp/dispatch',
        name: 'VppDispatch',
        component: () => import('@/views/vpp/Dispatch.vue'),
        meta: { module: 'vpp', title: '调度记录', icon: 'VideoPlay', keepAlive: true }
      },
      {
        path: 'vpp/settlement',
        name: 'VppSettlement',
        component: () => import('@/views/vpp/Settlement.vue'),
        meta: { module: 'vpp', title: '收益结算', icon: 'Money', keepAlive: true }
      }
    ]
  },
  // 404 兜底（A5 硬伤：乱敲 URL 白屏）——放在最后捕获所有未匹配路径
  {
    path: '/:pathMatch(.*)*',
    name: 'NotFound',
    component: () => import('@/views/error/NotFound.vue'),
    meta: { title: '页面不存在' }
  }
]

// ---- 动态菜单路由（能力先行）----
// sys_menu C 节点的 component 列有值时注册进布局路由（V20 种子暂未填值，填值即生效）；
// 组件解析不到回退 warn 并跳过，不白屏。静态路由仍是现有页面的权威来源。
const viewModules = import.meta.glob('../views/**/*.vue')
let dynamicSynced = false

function resolveView(component: string) {
  const key = component.replace(/^\/+/, '').replace(/\.vue$/, '')
  return viewModules[`../views/${key}.vue`] ?? viewModules[`../views/${key}/index.vue`]
}

/** 把菜单树里带 component 的页面注册为动态路由；返回本次新注册条数 */
function syncDynamicMenus(tree: MenuNode[]): number {
  if (dynamicSynced || !tree.length) {
    return 0
  }
  dynamicSynced = true
  let added = 0
  const walk = (nodes: MenuNode[]) => {
    for (const n of nodes) {
      if (n.type === 'C' && n.path && n.component) {
        const routeName = 'Dyn' + n.path.replace(/[^a-zA-Z0-9]/g, '')
        if (!router.getRoutes().some((r) => r.name === routeName)) {
          const view = resolveView(n.component)
          if (!view) {
            console.warn('[menu] 组件不存在，跳过动态路由:', n.component)
          } else {
            router.addRoute('Layout', {
              path: n.path.replace(/^\//, ''),
              name: routeName,
              component: view,
              meta: { title: n.name }
            })
            added++
          }
        }
      }
      if (n.children?.length) {
        walk(n.children)
      }
    }
  }
  walk(tree)
  return added
}

/**
 * 登出/换号时移除动态路由并复位标志（复审 P2-7）：
 * 否则同浏览器换账号登录会继承上一账号注册的路由（跨会话越权面）。
 * 当前种子 component 为空、暂无实际动态路由，此函数保证填值后语义安全。
 */
export function resetDynamicRoutes() {
  dynamicSynced = false
  for (const r of router.getRoutes()) {
    if (typeof r.name === 'string' && r.name.startsWith('Dyn')) {
      router.removeRoute(r.name)
    }
  }
}

const router = createRouter({
  history: createWebHistory(),
  routes
})

/** 用户 store 类型（router 守卫与单测共用） */
export type UserStore = ReturnType<typeof useUserStore>

/**
 * 路由是否对当前用户可见：租户模块（天花板）+ 管理员角色 + 角色菜单分配（子集）。
 * 菜单裁剪在 menuPathsReady 后生效；未 ready（拉取失败/旧会话）放行由菜单层兜底。
 */
export function canAccess(meta: RouteRecordRaw['meta'], userStore: UserStore, routePath = ''): boolean {
  const roles = (meta?.roles as string[] | undefined) || []
  // store 的 role 是布尔（isAdmin 语义），非角色字符串；用 isAdmin 判管理路由，
  // 原字符串 includes 永远不匹配导致 admin 页面连超管都进不去（E2E 发现）
  if (roles.length && !userStore.isAdmin) return false
  // superOnly：平台运营面仅超管（isSuperAdmin 看 rawRoles，admin 角色码不算平台方）
  if (meta?.superOnly && !userStore.isSuperAdmin) return false
  // 超管访问平台运营页：superOnly 已是最高门，直接放行（跳过下方模块/菜单路径裁剪）——
  // 旧版后端菜单未下发 /platform/tenants 等新路径时，直连 URL 或前端补的入口不被误拦；
  // 新版后端 menuPaths 含该路径后，超管同样放行，行为一致。
  if (meta?.superOnly && userStore.isSuperAdmin) return true
  const module = meta?.module as string | undefined
  // 模块拦截仅在本地快照完整（modules 非空）时生效；快照残缺（旧会话恢复中/失败）
  // 时放宽给 menuPathsReady 与菜单层兜底，避免信息不足误锁 404。
  if (module && userStore.modules.length > 0 && !userStore.modules.includes(module)) return false
  // 角色菜单：菜单页（有 module 元信息）须在可见路径集内；详情页等无 module 路由不受限。
  // /bigscreen 运行态入口无 sys_menu C 节点（后端从模块授权派生且超管不派生，见
  // SysMenuServiceImpl 派生注释），模块快照已含 bigscreen 即视为有权——
  // 否则超管/设计器用户点侧栏「数据大屏」被守卫弹回（五轮交互实测发现）
  if (module && module !== 'bigscreen' && userStore.menuPathsReady && routePath
      && !userStore.menuPaths.includes(routePath)) {
    return false
  }
  if (module === 'bigscreen' && userStore.menuPathsReady && routePath
      && !userStore.menuPaths.includes(routePath)
      && !userStore.menuPaths.includes('/admin/dashboard-designer')
      && !userStore.isSuperAdmin) {
    return false
  }
  return true
}

/**
 * 无权访问时的落点：第一个可访问的菜单页。
 * 不能固定回 Dashboard——未开通 dashboard 模块的租户会被反复重定向成死循环。
 */
export function fallbackRoute(userStore: UserStore) {
  const candidates = router.getRoutes().filter((r) => {
    // getRoutes() 的 r.path 已是归一化全路径；防御式补前缀以兼容相对定义
    const full = r.path.startsWith('/') ? r.path : '/' + r.path
    return r.meta.module && canAccess(r.meta, userStore, full)
  })
  // getRoutes 按匹配优先级排序而非声明顺序，首页可访问时优先落首页
  const first = candidates.find((r) => r.name === 'Dashboard') ?? candidates[0]
  return first?.name ? { name: first.name } : null
}

/**
 * 首页落点：平台超管回平台概览；租户用户按 首页概览 → 光储充概览 → 调度记录 取第一个已开通的页面。
 * 登录、Logo、已登录访问 /login 都走这里，不再固定 /dashboard 或 /platform。
 */
export function homeRoute(userStore: UserStore): string {
  const candidates = userStore.isSuperAdmin
    ? ['/platform', '/dashboard']
    : ['/dashboard', '/evcs/dashboard', '/vpp/dispatch']
  for (const path of candidates) {
    const resolved = router.resolve(path)
    if (resolved.name !== 'NotFound' && canAccess(resolved.meta, userStore, path)) return path
  }
  const fallback = fallbackRoute(userStore)
  return fallback ? router.resolve(fallback).path : '/login'
}

/** 菜单树里授权已过期（locked）的 C 节点路径集 */
function collectLockedPaths(tree: MenuNode[]): string[] {
  const locked: string[] = []
  const walk = (nodes: MenuNode[]) => {
    for (const n of nodes) {
      if (n.type === 'C' && n.path && n.locked) locked.push(n.path)
      if (n.children?.length) walk(n.children)
    }
  }
  walk(tree)
  return locked
}

router.beforeEach(async (to) => {
  const userStore = useUserStore()
  if (to.meta.public) {
    // 复审 F-13：已登录访问 /login 回首页（避免用另一账号静默覆盖当前会话）
    if (to.path === '/login' && localStorage.getItem('ems_token')) return homeRoute(userStore)
    return true
  }
  if (!userStore.token) {
    return { name: 'Login', query: { redirect: to.fullPath } }
  }
  // 会话自愈：token 在但本地快照残缺（升级部署/缓存损坏/旧版本残留）时，
  // 先经 /auth/me 重建角色与模块快照；令牌失效则登出回登录页，
  // 不再把用户锁在 404 死页。
  if (!userStore.userInfo.username) {
    const ok = await userStore.initSession()
    if (!ok) return { name: 'Login', query: { redirect: to.fullPath } }
  }
  // 菜单树驱动动态路由：本次注册了新路由且当前导航未匹配到任何记录时，重放一次导航
  if (syncDynamicMenus(userStore.menuTree) > 0 && to.matched.length === 0) {
    return { path: to.path, query: to.query, hash: to.hash }
  }
  const meta = to.meta as RouteRecordRaw['meta']
  // locked 路径（授权已过期）：菜单已禁用，直访 URL 在守卫层拦截并提示
  if (meta?.module && userStore.menuTree.length > 0
      && collectLockedPaths(userStore.menuTree).includes(to.path)) {
    ElMessage.warning('该功能模块授权已过期，请续费后使用（已返回可访问页面）')
    const fb = fallbackRoute(userStore)
    return fb ?? { name: 'NotFound', params: { pathMatch: to.path.slice(1).split('/') } }
  }
  // 菜单隐藏 ≠ 无权访问：直接敲 URL 也必须按模块/角色拦截
  if (canAccess(meta, userStore, to.path)) {
    return true
  }
  // 无权访问：按原因给出提示，避免静默跳首页让用户困惑
  const module = meta?.module as string | undefined
  if (module && userStore.modules.length > 0 && !userStore.modules.includes(module)) {
    ElMessage.warning('该功能模块未开通，已为你返回可访问页面')
  } else if (meta?.superOnly && !userStore.isSuperAdmin) {
    ElMessage.warning('该页面仅平台超级管理员可访问')
  } else if ((meta?.roles as string[] | undefined)?.length && !userStore.isAdmin) {
    ElMessage.warning('该页面需要管理员权限')
  } else if (module && userStore.menuPathsReady && !userStore.menuPaths.includes(to.path)) {
    ElMessage.warning('该页面未开通或已过期，已为你返回可访问页面')
  }
  const fallback = fallbackRoute(userStore)
  if (fallback) return fallback
  // 一个可访问页面都没有：原地展示 404，避免重定向循环（正常会话不应到达）
  return { name: 'NotFound', params: { pathMatch: to.path.slice(1).split('/') } }
})

// 标签页标题跟随路由（404/登录/各业务页）；平台名用当前白标 systemName，动态白标切租户后一致
router.afterEach((to) => {
  const appStore = useAppStore()
  const title = to.meta.title as string | undefined
  document.title = title ? `${title} · ${appStore.systemName}` : appStore.systemName
})

export default router
