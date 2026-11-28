<template>
  <el-container class="layout">
    <el-aside :width="appStore.sidebarCollapsed ? '64px' : '228px'" class="aside">
      <BrandLogo :collapsed="appStore.sidebarCollapsed" />
      <el-scrollbar class="menu-scroll">
        <!-- 场景菜单：随顶部场景切换器变化，只含当前场景的业务分组 -->
        <SidebarMenuGroup
          :items="sceneMenuItems"
          :collapsed="appStore.sidebarCollapsed"
          :default-openeds="sceneOpeneds"
          :menu-key="sceneMenuKey"
        />
      </el-scrollbar>
      <!-- 通用菜单：首页/组织管理固定在侧栏底部，切场景时位置与顺序都不变 -->
      <div v-if="commonMenuItems.length" class="common-menu">
        <div v-if="!appStore.sidebarCollapsed" class="common-menu-title">通用</div>
        <SidebarMenuGroup :items="commonMenuItems" :collapsed="appStore.sidebarCollapsed" />
      </div>
      <!-- 底部大屏入口：投屏场景常用，放侧栏底比藏进菜单更顺手。
           仅对开通 bigscreen 积木的租户用户显示（超管投屏走平台概览大屏方向，不常驻此入口） -->
      <div v-if="bigscreenVisible" class="aside-foot">
        <el-button text class="bigscreen-btn" @click="openBigscreen">
          <el-icon :size="16"><DataBoard /></el-icon>
          <span v-if="!appStore.sidebarCollapsed">数据大屏</span>
        </el-button>
      </div>
    </el-aside>

    <el-container class="right-side">
      <el-header class="header" :height="`var(--header-height)`">
        <div class="header-left">
          <el-button text class="collapse-btn" @click="appStore.toggleSidebar()">
            <el-icon :size="18">
              <Expand v-if="appStore.sidebarCollapsed" />
              <Fold v-else />
            </el-icon>
          </el-button>
          <!-- 场景切换：多场景租户常驻顶部，随时换视角；单场景/超管不显示 -->
          <el-dropdown v-if="userStore.needsScenePicker" trigger="click" @command="switchScene">
            <span class="scene-switch">
              <el-icon :size="15"><component :is="userStore.currentScene?.icon || 'Menu'" /></el-icon>
              <span>{{ userStore.currentScene?.name || '场景' }}</span>
              <el-icon :size="12"><ArrowDown /></el-icon>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item
                  v-for="s in userStore.availableScenes"
                  :key="s.key"
                  :command="s.key"
                  :disabled="s.key === userStore.currentScene?.key"
                >
                  {{ s.name }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-breadcrumb separator="/">
            <el-breadcrumb-item :to="{ path: isSuperAdmin ? '/platform' : userStore.currentScene?.home || '/dashboard' }">
              {{ isSuperAdmin ? '平台概览' : '首页' }}
            </el-breadcrumb-item>
            <el-breadcrumb-item v-if="route.meta.title">{{ route.meta.title }}</el-breadcrumb-item>
          </el-breadcrumb>
        </div>
        <div class="header-right">
          <el-tooltip :content="theme.theme.value === 'dark' ? '切换亮色' : '切换暗色'" placement="bottom">
            <el-button text class="icon-btn" @click="theme.toggle()">
              <el-icon :size="18">
                <Sunny v-if="theme.theme.value === 'dark'" />
                <Moon v-else />
              </el-icon>
            </el-button>
          </el-tooltip>
          <el-dropdown @command="handleCommand">
            <span class="user">
              <el-avatar :size="28" class="avatar">
                {{ avatarText }}
              </el-avatar>
              <span class="user-name">{{ userStore.userInfo.nickname || userStore.userInfo.username }}</span>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile">
                  <el-icon><User /></el-icon>个人中心
                </el-dropdown-item>
                <el-dropdown-item command="logout" divided>
                  <el-icon><SwitchButton /></el-icon>退出登录
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
<!-- 首登/管理员重置后的改密提醒（V55 mustChangePassword）：不用 ElNotification 浮层——
     右上角浮层会物理拦截主题切换与头像菜单（实测点击被 role=alert 节点拦截）。
     改为 header 下方内嵌横幅：不遮任何控件、可关闭、点「去修改」直达个人中心。 -->
<div v-if="showPwdBanner" class="pwd-banner">
  <el-icon :size="15" class="pwd-banner-icon"><WarningFilled /></el-icon>
  <span>当前使用初始/重置密码，建议尽快修改以保证账号安全。</span>
  <el-button size="small" type="warning" plain class="pwd-banner-btn" @click="goProfile">去修改</el-button>
  <el-button text size="small" class="pwd-banner-close" @click="dismissPwdBanner">
    <el-icon :size="14"><Close /></el-icon>
  </el-button>
</div>
      <el-main class="main">
        <!-- 列表/仪表页路由 meta.keepAlive 缓存组件状态：切走再切回不重新请求；
             向导等未标记页面不进 include 名单，正常渲染不留缓存。
             keep-alive 必须常驻：v-if 挂在它上面会在切到非缓存页时把实例连同缓存一起卸载（复审 P1）。
             include 按组件名累积：KeepAlive 对未声明 name 的 SFC 自动回退用推断名（= 文件名，Vue 3.2.34+）。
             transition 让页面以轻微上浮淡入，消除旧版「整屏空白→硬切」的生硬感 -->
        <router-view v-slot="{ Component, route: r }">
          <transition name="page">
            <keep-alive :include="keepAliveNames">
              <component :is="Component" :key="r.path" :data-keep-alive-note="noteKeepAlive(Component, r)" />
            </keep-alive>
          </transition>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
  <ProfileDialog v-model="profileVisible" />
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter, type RouteLocationNormalized } from 'vue-router'
import type { Component } from 'vue'
import { ElNotification } from 'element-plus'
import { subscribeRealtime } from '@/api/realtime'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'
import { useTheme } from '@/composables/useTheme'
import { COMMON_GROUPS } from '@/constants/scenes'
import BrandLogo from '@/components/BrandLogo.vue'
import ProfileDialog from '@/components/ProfileDialog.vue'
import SidebarMenuGroup from '@/components/SidebarMenuGroup.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const appStore = useAppStore()
const theme = useTheme()

/** 个人中心弹窗（头像下拉入口：改资料 + 改密码） */
const profileVisible = ref(false)

// 改密提醒横幅（V55 mustChangePassword）：header 下方内嵌，不遮右上角控件；
// 本会话内关闭后不再弹（下个会话若仍是初始密码会再提醒）
const pwdBannerDismissed = ref(false)
const showPwdBanner = computed(() => userStore.userInfo.mustChangePassword === true && !pwdBannerDismissed.value)
function dismissPwdBanner() {
  pwdBannerDismissed.value = true
}
function goProfile() {
  pwdBannerDismissed.value = true
  profileVisible.value = true
}

/** 平台超管 = 平台运营单域：无业务场景切换，左侧菜单直接是平台运营菜单 */
const isSuperAdmin = computed(() => userStore.isSuperAdmin)

onMounted(() => {
  appStore.loadWhiteLabel()
  // 后台重校验可见菜单：管理员调整分配后无需等下次登录（守卫用 localStorage 热数据即时生效）
  userStore.loadMyMenus()
  // 菜单树回来后按当前页面路径对齐场景：刷新页面时记忆场景与 URL 不一致会被纠正
  void userStore.loadMyMenuTree().then(() => userStore.syncSceneFromPath(route.path))
})

// 全局告警推送（R51 实测）：此前只有「告警中心页」订阅 alert.fired——
// 用户在首页/工单/报表时紧急告警完全无感知（SSE 连上但无人消费）。
// 布局层统一订阅：任意页面都能收到新告警弹窗，点击直达告警中心；
// 紧急告警不自动消失（duration 0），需用户确认。
// 平台超管不订阅业务告警弹窗（R60 用户定界）：平台账号是运维账号，
// 告警响应是租户运营职责——演示数据池（平台马甲租户名下站点）的告警
// 不该在平台账号上弹窗打扰；告警中心页仍可主动查看（页面视角不变）。
const offGlobalAlert = subscribeRealtime((event, data) => {
  if (event !== 'alert.fired') return
  if (isSuperAdmin.value) return
  const a = data as { level?: string; message?: string; metric?: string }
  const urgent = a.level === 'urgent'
  ElNotification({
    title: urgent ? '紧急告警' : '新告警',
    message: a.message || a.metric || '设备告警',
    type: urgent ? 'error' : a.level === 'important' ? 'warning' : 'info',
    duration: urgent ? 0 : 6000,
    onClick: () => {
      void router.push('/alert/center')
    }
  })
})
onUnmounted(() => offGlobalAlert())

// 响应式（R8）：窄视口（<768px，手机/分屏）自动折叠侧边栏——固定 228px 侧边栏
// 在 390px 视口下占近半宽，标题竖排、表格压扁，页面完全不可用。
// 仅折叠不锁定：宽屏手动展开不受影响；用户手动切换仍优先（进入窄屏折叠一次）
const MOBILE_BREAKPOINT = 768
function applyResponsiveSidebar() {
  if (window.innerWidth < MOBILE_BREAKPOINT && !appStore.sidebarCollapsed) {
    appStore.toggleSidebar()
  }
}
onMounted(() => {
  applyResponsiveSidebar()
  window.addEventListener('resize', applyResponsiveSidebar)
})
onUnmounted(() => window.removeEventListener('resize', applyResponsiveSidebar))

// ---- keep-alive include 名单（渲染期累积，幂等）----
// meta.keepAlive 的页面把自身组件名（name ?? SFC 推断名）注册进 include；
// 未注册页面（向导等）渲染时不缓存，实例随路由切换销毁。
// 约束：include 按组件名匹配，本仓库 SFC 名 = 文件名，必须保证全站 .vue 文件名唯一
//（新增页面若与既有 keepAlive 页面同名会被误缓存）；已核验当前无同名冲突，
// 实测 dashboard → 非缓存页 → dashboard，overview 接口仅 1 次请求（缓存生效）。
const keepAliveNames = ref<string[]>([])
function noteKeepAlive(Component: Component, r: RouteLocationNormalized): undefined {
  if (r.meta.keepAlive && Component && typeof Component === 'object') {
    const def = Component as { name?: string; __name?: string }
    const name = def.name ?? def.__name
    if (name && !keepAliveNames.value.includes(name)) {
      keepAliveNames.value = [...keepAliveNames.value, name]
    }
  }
  return undefined
}

const avatarText = computed(() => {
  const name = userStore.userInfo.nickname || userStore.userInfo.username || '?'
  return name.slice(0, 1).toUpperCase()
})

interface MenuItem {
  path: string
  title: string
  icon: string
  /** 授权过期锁定：后端菜单树下发 locked=true 时菜单禁用（锁图标+不可点击），不弹窗提示 */
  locked?: boolean
  children?: Array<{ path: string; title: string; locked?: boolean }>
}

/**
 * 侧边栏菜单：优先后端菜单树（/me/menu-tree，服务端已按「租户模块 ∩ 角色菜单」剪枝，
 * 分组/顺序/命名由 sys_menu 驱动，管理员改分配后无需发版）；树为空（未加载/后端未升级）
 * 时回退静态 IA（legacyMenuItems），滚动部署期不白屏。
 *
 * 多场景租户（≥2 个已开通场景）只渲染当前场景的分组 + 公共分组（首页/组织管理/平台管理），
 * 把「工商储 / 光储充 / 虚拟电厂」从平铺混排改成一次只看一个域；单场景租户与超管不过滤。
 */
const iconByPath: Record<string, string> = {
  '/dashboard': 'Odometer',
  '/platform': 'Monitor',
  '/storage-group': 'Histogram',
  '/evcs': 'Lightning',
  '/vpp': 'Connection',
  '/system': 'Setting'
}

function iconOf(path: string | undefined, type: string): string {
  if (path && iconByPath[path]) {
    return iconByPath[path]
  }
  return type === 'M' ? 'Menu' : 'Document'
}

const menuItems = computed<MenuItem[]>(() => {
  const tree = userStore.menuTree
  if (tree.length) {
    const items = tree
      .filter((n) => n.type === 'M')
      .map((dir) => {
        const children = (dir.children || [])
          .filter((c) => c.type === 'C' && c.path)
          .map((c) => ({ path: (c.path || '').replace(/^\//, ''), title: c.name, locked: !!c.locked }))
        return { dir, children }
      })
      .filter((d) => d.children.length)
      .map((d): MenuItem => {
        // 单子节点的目录（如 首页[仅首页概览]）提为一级菜单项，
        // 避免「首页 → 首页概览」无意义的层级嵌套（超管/租户统一口径）；多子节点目录保持分组
        if (d.children.length === 1) {
          const only = d.children[0]
          return {
            path: only.path,
            title: only.title,
            icon: iconOf('/' + only.path, 'C'),
            locked: only.locked,
          }
        }
        return {
          path: (d.dir.path || `dir-${d.dir.id}`).replace(/^\//, ''),
          title: d.dir.name,
          icon: iconOf(d.dir.path, d.dir.type),
          children: d.children,
        }
      })
    // 兼容层（旧版后端）：菜单树未下发客户管理（/platform/tenants）时，超管场景前端补一级入口，
    // 保证开通向导本地可看；新版后端 menuPaths 含该路径后自动不补，不会重复。
    if (
      isSuperAdmin.value &&
      userStore.menuPathsReady &&
      !userStore.menuPaths.includes('/platform/tenants') &&
      !items.some((it) => it.path === 'platform/tenants')
    ) {
      const idx = items.findIndex((it) => it.path === 'platform')
      items.splice(idx >= 0 ? idx + 1 : items.length, 0, {
        path: 'platform/tenants',
        title: '客户管理',
        icon: 'User',
      })
    }
    return items
  }
  return legacyMenuItems.value
})

/** 侧边栏菜单：按当前场景过滤（多场景租户），单场景/超管保持全量平铺 */
const sceneMenuItems = computed<MenuItem[]>(() => {
  const items = menuItems.value
  const scene = userStore.currentScene
  if (!userStore.needsScenePicker || !scene) return items
  const norm = (p: string) => p.replace(/^\//, '')
  const allowed = new Set(scene.groups.map(norm))
  return items.filter((it) => allowed.has(it.path))
})

/** 多场景时场景菜单只有一个分组目录，进场景即展开（不让侧栏只剩一行折叠标题） */
const sceneOpeneds = computed<string[]>(() => {
  const scene = userStore.currentScene
  if (!userStore.needsScenePicker || !scene) return []
  return scene.groups.map((g) => g.replace(/^\//, ''))
})

/** 切换场景时重建菜单，使 default-openeds 重新生效，同时清掉上一场景的展开状态 */
const sceneMenuKey = computed(() => sceneMenuItems.value.map((it) => it.path).join('|'))

/** 通用菜单（首页概览、组织管理、平台/系统管理）：固定在侧栏底部，不随场景切换增删或移位。
 * 单场景租户与超管不拆分——全量菜单本身就是一个域，拆开反而多一层。
 */
const commonMenuItems = computed<MenuItem[]>(() => {
  if (!userStore.needsScenePicker) return []
  const norm = (p: string) => p.replace(/^\//, '')
  const allowed = new Set(COMMON_GROUPS.map(norm))
  return menuItems.value.filter((it) => allowed.has(it.path))
})

/** 顶部场景切换：先记选择再跳该场景落地页（跨场景时当前页不属于新场景，必须跳转） */
function switchScene(key: string) {
  const target = userStore.availableScenes.find((s) => s.key === key)
  if (!target) return
  userStore.setScene(target.key)
  router.push(target.home)
}

/** 静态 IA（历史行为，作为菜单树不可用时的兜底） */
const legacyMenuItems = computed<MenuItem[]>(() => {
  const has = (code: string) => userStore.modules.includes(code)
  // 角色菜单裁剪：ready 后按后端 /users/me/menus 的路径集过滤（租户模块 ∩ 角色菜单）；
  // 未 ready（如首次登录拉取失败）不裁剪，避免误锁
  const menuAllowed = (routePath: string) =>
    !userStore.menuPathsReady || userStore.menuPaths.includes('/' + routePath)
  const items: MenuItem[] = []

  if (has('dashboard') && menuAllowed('dashboard')) {
    items.push({ path: 'dashboard', title: '首页概览', icon: 'Odometer' })
  }
  if (has('storage') || has('energy') || has('revenue') || has('alert')) {
    const storageChildren: NonNullable<MenuItem['children']> = []
    if (has('storage') && menuAllowed('strategy/energy-storage'))
      storageChildren.push({ path: 'strategy/energy-storage', title: '储能策略' })
    if (has('energy') && menuAllowed('energy/analysis'))
      storageChildren.push({ path: 'energy/analysis', title: '能耗分析' })
    if (has('revenue') && menuAllowed('revenue/report'))
      storageChildren.push({ path: 'revenue/report', title: '收益报表' })
    if (has('alert') && menuAllowed('alert/center'))
      storageChildren.push({ path: 'alert/center', title: '告警中心' })
    if (storageChildren.length)
      items.push({ path: 'storage-group', title: '工商储', icon: 'Histogram', children: storageChildren })
  }
  if (has('evcs')) {
    const evcsChildren = [
      { path: 'evcs/dashboard', title: '光储充概览' },
      { path: 'evcs/chargers', title: '充电桩监控' },
      { path: 'evcs/storage', title: '储能管理' },
      { path: 'evcs/revenue', title: '光储充营收' }
    ].filter((c) => menuAllowed(c.path))
    if (evcsChildren.length) {
      items.push({ path: 'evcs', title: '光储充', icon: 'Lightning', children: evcsChildren })
    }
  }
  if (has('vpp')) {
    const vppChildren = [
      { path: 'vpp/signing', title: '签约管理' },
      { path: 'vpp/dispatch', title: '调度记录' },
      { path: 'vpp/settlement', title: '收益结算' }
    ].filter((c) => menuAllowed(c.path))
    if (vppChildren.length) {
      items.push({ path: 'vpp', title: '虚拟电厂', icon: 'Connection', children: vppChildren })
    }
  }
  if ((userStore.isAdmin || userStore.isSuperAdmin) && has('admin')) {
    const systemChildren = [
      // 客户管理/开通向导（平台超管）：客户主表 + 开通 + 白标入口
      { path: 'platform/tenants', title: '客户管理' },
      // 平台侧运营管理：平台自己的 用户/角色/菜单（租户侧对应能力在 org 域自服务）
      { path: 'admin/users', title: '用户管理' },
      { path: 'admin/roles', title: '角色管理' },
      { path: 'admin/menus', title: '菜单管理' },
      { path: 'asset/sites', title: '站点管理' },
      { path: 'asset/devices', title: '设备列表' },
      { path: 'admin/products', title: '产品物模型' },
      { path: 'admin/ocpp', title: '充电桩(OCPP)' },
      { path: 'asset/wizard', title: '设备接入向导' },
      { path: 'alert/rules', title: '告警规则' },
      { path: 'asset/tariff', title: '电价方案' },
      { path: 'admin/operation-logs', title: '操作日志' }
    ].filter((c) => menuAllowed(c.path))
    if (systemChildren.length) {
      items.push({ path: 'system', title: '系统管理', icon: 'Setting', children: systemChildren })
    }
  }
  return items
})

/** 大屏入口可见性：租户开通 bigscreen 积木、且后端可见路径含派生运行态 /bigscreen 才显示；
     平台超管不常驻（平台概览后续可做大屏展示）。菜单未 ready 或已撤销大屏授权时不显示，
     与路由守卫 canAccess 同源，避免「按钮可见但直访被拒」的断点。 */
const bigscreenVisible = computed(
  () =>
    !isSuperAdmin.value &&
    userStore.modules.includes('bigscreen') &&
    userStore.menuPathsReady &&
    userStore.menuPaths.includes('/bigscreen')
)

/** 大屏是独立全屏视图（自带 1920×1080 缩放），新标签页打开不打断当前会话 */
function openBigscreen() {
  const href = router.resolve('/bigscreen').href
  window.open(href, '_blank', 'noopener,noreferrer')
}

async function handleCommand(cmd: string) {
  if (cmd === 'profile') {
    profileVisible.value = true
  } else if (cmd === 'logout') {
    await userStore.logout()
    router.push('/login')
  }
}
</script>

<style scoped>
.layout {
  height: 100vh;
}
.aside {
  background: var(--bg-card);
  border-right: 1px solid var(--border-base);
  transition: width 0.2s ease;
  display: flex;
  flex-direction: column;
}
/* 顶部场景切换器（旧版侧栏 radio 切换器已随场景入口重构移除） */
.scene-switch {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--brand-600);
  background: color-mix(in srgb, var(--brand-600) 9%, transparent);
  border: 1px solid color-mix(in srgb, var(--brand-600) 22%, transparent);
  cursor: pointer;
  outline: none;
  transition: background-color 0.16s ease;
}
.scene-switch:hover {
  background: color-mix(in srgb, var(--brand-600) 16%, transparent);
}
.menu-scroll {
  flex: 1;
}
/* 通用菜单：底部固定区，滚动区外，切场景不位移 */
.common-menu {
  border-top: 1px solid var(--border-base);
  padding-top: 4px;
  max-height: 46%;
  overflow-y: auto;
  flex-shrink: 0;
}
.common-menu-title {
  padding: 2px 16px 4px;
  font-size: 11px;
  letter-spacing: 0.08em;
  color: var(--text-muted);
}
.aside-foot {
  border-top: 1px solid var(--border-base);
  padding: 10px 12px;
  display: flex;
}
/* 紧邻通用菜单时不重复画线：两者读作同一个底部固定区（菜单项在上、动作按钮在下）。
   单场景/超管没有通用区时仍保留这条线，避免按钮悬空。 */
.common-menu + .aside-foot {
  border-top: none;
  padding-top: 2px;
}
.bigscreen-btn {
  width: 100%;
  justify-content: flex-start;
  gap: 8px;
  color: var(--text-secondary);
  font-size: 13px;
}
.bigscreen-btn:hover {
  color: var(--brand-600);
}
.right-side {
  min-width: 0;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--bg-card);
  border-bottom: 1px solid var(--border-base);
  padding: 0 20px;
}
.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.icon-btn,
.collapse-btn {
  color: var(--text-secondary);
}
.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.user {
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 10px;
  color: var(--text-primary);
  outline: none;
  padding: 4px 6px;
  border-radius: var(--radius-control);
  transition: background-color 0.16s ease;
}
.user:hover {
  background: var(--bg-hover);
}
.user-name {
  font-size: 13px;
  font-weight: 500;
}
.avatar {
  background: linear-gradient(135deg, var(--brand-500), var(--brand-700));
  color: #fff;
  font-size: 13px;
  font-weight: 600;
}
.main {
  background: var(--bg-page);
  padding: 0;
  overflow-y: auto;
  scroll-behavior: smooth;
}
/* 改密提醒横幅：内嵌不遮挡，warning 语义色随亮暗主题 */
.pwd-banner {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 20px;
  background: var(--el-color-warning-light-9);
  border-bottom: 1px solid var(--el-color-warning-light-7);
  color: var(--el-color-warning-dark-2);
  font-size: 13px;
}
.pwd-banner-btn {
  margin-left: auto;
}
.pwd-banner-close {
  color: inherit;
}
</style>
