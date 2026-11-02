import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { useUserStore } from '@/stores/user'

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
    meta: { title: '数据大屏' }
  },
  {
    path: '/',
    component: () => import('@/layouts/BasicLayout.vue'),
    redirect: '/dashboard',
    children: [
      {
        path: 'dashboard',
        name: 'Dashboard',
        component: () => import('@/views/dashboard/Index.vue'),
        meta: { module: 'dashboard', title: '首页概览', icon: 'Odometer', keepAlive: true }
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
        path: 'alert/center',
        name: 'AlertCenter',
        component: () => import('@/views/alert/Center.vue'),
        meta: { module: 'alert', title: '告警中心', icon: 'Bell', keepAlive: true }
      },
      {
        path: 'admin/sites',
        name: 'AdminSites',
        component: () => import('@/views/admin/Sites.vue'),
        meta: { module: 'admin', title: '站点管理', icon: 'OfficeBuilding', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'admin/devices',
        name: 'AdminDevices',
        component: () => import('@/views/admin/Devices.vue'),
        meta: { module: 'admin', title: '设备管理', icon: 'Monitor', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'admin/users',
        name: 'AdminUsers',
        component: () => import('@/views/admin/Users.vue'),
        meta: { module: 'admin', title: '用户管理', icon: 'User', roles: ['admin'], keepAlive: true }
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
        path: 'system/alert-rules',
        name: 'SystemAlertRules',
        component: () => import('@/views/admin/AlertRules.vue'),
        meta: { module: 'admin', title: '告警规则', icon: 'Bell', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'system/tariff-schemes',
        name: 'SystemTariffSchemes',
        component: () => import('@/views/admin/TariffSchemes.vue'),
        meta: { module: 'admin', title: '电价方案', icon: 'Coin', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'system/white-label',
        name: 'SystemWhiteLabel',
        component: () => import('@/views/admin/WhiteLabel.vue'),
        meta: { module: 'admin', title: '白标设置', icon: 'Brush', roles: ['admin'] }
      },
      {
        path: 'system/roles',
        name: 'SystemRoles',
        component: () => import('@/views/admin/Roles.vue'),
        meta: { module: 'admin', title: '角色管理', icon: 'Key', roles: ['admin'], keepAlive: true }
      },
      {
        path: 'system/user-sites',
        name: 'SystemUserSites',
        component: () => import('@/views/admin/UserSites.vue'),
        meta: { module: 'admin', title: '用户站点绑定', icon: 'Connection', roles: ['admin'] }
      },
      {
        path: 'devices/:id',
        name: 'DeviceDetail',
        component: () => import('@/views/device/DeviceDetail.vue'),
        meta: { title: '设备详情' }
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
        path: 'wizard/device',
        name: 'DeviceWizard',
        component: () => import('@/views/wizard/DeviceWizard.vue'),
        meta: { module: 'admin', title: '设备接入向导', icon: 'Aim', roles: ['admin'] }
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

const router = createRouter({
  history: createWebHistory(),
  routes
})

type UserStore = ReturnType<typeof useUserStore>

/** 路由是否对当前用户可见：与 BasicLayout 菜单同口径（租户开通模块 + 管理员角色） */
function canAccess(meta: RouteRecordRaw['meta'], userStore: UserStore): boolean {
  const roles = (meta?.roles as string[] | undefined) || []
  // store 的 role 是布尔（isAdmin 语义），非角色字符串；用 isAdmin 判管理路由，
  // 原字符串 includes 永远不匹配导致 admin 页面连超管都进不去（E2E 发现）
  if (roles.length && !userStore.isAdmin) return false
  const module = meta?.module as string | undefined
  return !module || userStore.modules.includes(module)
}

/**
 * 无权访问时的落点：第一个可访问的菜单页。
 * 不能固定回 Dashboard——未开通 dashboard 模块的租户会被反复重定向成死循环。
 */
function fallbackRoute(userStore: UserStore) {
  const candidates = router.getRoutes().filter((r) => r.meta.module && canAccess(r.meta, userStore))
  // getRoutes 按匹配优先级排序而非声明顺序，首页可访问时优先落首页
  const first = candidates.find((r) => r.name === 'Dashboard') ?? candidates[0]
  return first?.name ? { name: first.name } : null
}

router.beforeEach((to) => {
  const userStore = useUserStore()
  if (to.meta.public) return true
  if (!userStore.token) {
    return { name: 'Login', query: { redirect: to.fullPath } }
  }
  // 菜单隐藏 ≠ 无权访问：直接敲 URL 也必须按模块/角色拦截
  if (canAccess(to.meta, userStore)) return true
  const fallback = fallbackRoute(userStore)
  if (fallback) return fallback
  // 一个可访问页面都没有（如旧会话缓存缺 modules）：原地展示 404，避免重定向循环
  return { name: 'NotFound', params: { pathMatch: to.path.slice(1).split('/') } }
})

// 标签页标题跟随路由（404/登录/各业务页）
router.afterEach((to) => {
  const title = to.meta.title as string | undefined
  document.title = title ? `${title} · 工商业能源管理系统` : '工商业能源管理系统'
})

export default router
