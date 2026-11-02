<template>
  <el-container class="layout">
    <el-aside :width="appStore.sidebarCollapsed ? '64px' : '220px'" class="aside">
      <BrandLogo :collapsed="appStore.sidebarCollapsed" />
      <el-scrollbar class="menu-scroll">
        <el-menu
          :default-active="route.path"
          router
          :collapse="appStore.sidebarCollapsed"
          :collapse-transition="false"
          class="menu"
        >
          <template v-for="item in menuItems" :key="item.path">
            <el-sub-menu v-if="item.children?.length" :index="item.path">
              <template #title>
                <el-icon><component :is="item.icon" /></el-icon>
                <span>{{ item.title }}</span>
              </template>
              <el-menu-item v-for="child in item.children" :key="child.path" :index="'/' + child.path">
                <template #title>{{ child.title }}</template>
              </el-menu-item>
            </el-sub-menu>
            <el-menu-item v-else :index="'/' + item.path">
              <el-icon><component :is="item.icon" /></el-icon>
              <template #title>{{ item.title }}</template>
            </el-menu-item>
          </template>
        </el-menu>
      </el-scrollbar>
    </el-aside>

    <el-container class="right-side">
      <el-header class="header" :height="`var(--header-height)`">
        <div class="header-left">
          <el-button text @click="appStore.toggleSidebar()">
            <el-icon :size="18">
              <Expand v-if="appStore.sidebarCollapsed" />
              <Fold v-else />
            </el-icon>
          </el-button>
          <el-breadcrumb separator="/">
            <el-breadcrumb-item :to="{ path: '/dashboard' }">首页</el-breadcrumb-item>
            <el-breadcrumb-item v-if="route.meta.title">{{ route.meta.title }}</el-breadcrumb-item>
          </el-breadcrumb>
        </div>
        <div class="header-right">
          <el-tooltip :content="theme.theme.value === 'dark' ? '切换亮色' : '切换暗色'">
            <el-button text class="theme-btn" @click="theme.toggle()">
              <el-icon :size="18">
                <Sunny v-if="theme.theme.value === 'dark'" />
                <Moon v-else />
              </el-icon>
            </el-button>
          </el-tooltip>
          <el-dropdown @command="handleCommand">
            <span class="user">
              <el-avatar :size="26" class="avatar">
                {{ avatarText }}
              </el-avatar>
              {{ userStore.userInfo.nickname || userStore.userInfo.username }}
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <el-main class="main">
        <!-- 列表/仪表页路由 meta.keepAlive 缓存组件状态：切走再切回不重新请求；
             向导等未标记页面走普通渲染，避免表单半途状态残留 -->
        <router-view v-slot="{ Component, route: r }">
          <keep-alive>
            <component :is="Component" v-if="r.meta.keepAlive" :key="r.name" />
          </keep-alive>
          <component :is="Component" v-if="!r.meta.keepAlive" :key="r.name" />
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'
import { useTheme } from '@/composables/useTheme'
import BrandLogo from '@/components/BrandLogo.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const appStore = useAppStore()
const theme = useTheme()

onMounted(() => {
  appStore.loadWhiteLabel()
})

const avatarText = computed(() => {
  const name = userStore.userInfo.nickname || userStore.userInfo.username || '?'
  return name.slice(0, 1).toUpperCase()
})

interface MenuItem {
  path: string
  title: string
  icon: string
  children?: Array<{ path: string; title: string }>
}

/**
 * 菜单 IA（重写定版）：
 * 首页 / 工商储（策略+分析+收益+告警）/ 光储充 / 虚拟电厂 / 系统管理。
 * 修复：储能策略原错挂首页下；admin/products 有路由无菜单入口。
 */
const menuItems = computed<MenuItem[]>(() => {
  const has = (code: string) => userStore.modules.includes(code)
  const items: MenuItem[] = []

  if (has('dashboard')) {
    items.push({ path: 'dashboard', title: '首页概览', icon: 'Odometer' })
  }
  if (has('storage') || has('energy') || has('revenue') || has('alert')) {
    const storageChildren: NonNullable<MenuItem['children']> = []
    if (has('storage')) storageChildren.push({ path: 'strategy/energy-storage', title: '储能策略' })
    if (has('energy')) storageChildren.push({ path: 'energy/analysis', title: '能耗分析' })
    if (has('revenue')) storageChildren.push({ path: 'revenue/report', title: '收益报表' })
    if (has('alert')) storageChildren.push({ path: 'alert/center', title: '告警中心' })
    items.push({ path: 'storage-group', title: '工商储', icon: 'Histogram', children: storageChildren })
  }
  if (has('evcs')) {
    items.push({
      path: 'evcs',
      title: '光储充',
      icon: 'Lightning',
      children: [
        { path: 'evcs/dashboard', title: '光储充概览' },
        { path: 'evcs/chargers', title: '充电桩监控' },
        { path: 'evcs/storage', title: '储能管理' },
        { path: 'evcs/revenue', title: '光储充营收' }
      ]
    })
  }
  if (has('vpp')) {
    items.push({
      path: 'vpp',
      title: '虚拟电厂',
      icon: 'Connection',
      children: [
        { path: 'vpp/signing', title: '签约管理' },
        { path: 'vpp/dispatch', title: '调度记录' },
        { path: 'vpp/settlement', title: '收益结算' }
      ]
    })
  }
  if (userStore.isAdmin && has('admin')) {
    items.push({
      path: 'system',
      title: '系统管理',
      icon: 'Setting',
      children: [
        { path: 'admin/sites', title: '站点管理' },
        { path: 'admin/devices', title: '设备列表' },
        { path: 'admin/products', title: '产品物模型' },
        { path: 'wizard/device', title: '设备接入向导' },
        { path: 'admin/users', title: '用户管理' },
        { path: 'system/roles', title: '角色管理' },
        { path: 'system/user-sites', title: '用户站点绑定' },
        { path: 'system/alert-rules', title: '告警规则' },
        { path: 'system/tariff-schemes', title: '电价方案' },
        { path: 'system/white-label', title: '白标设置' },
        { path: 'admin/operation-logs', title: '操作日志' }
      ]
    })
  }
  return items
})

async function handleCommand(cmd: string) {
  if (cmd === 'logout') {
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
  transition: width 0.2s;
  display: flex;
  flex-direction: column;
}
.menu-scroll {
  flex: 1;
}
.menu {
  border-right: none;
  background: transparent;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: var(--text-secondary);
  --el-menu-hover-bg-color: var(--bg-hover);
  --el-menu-active-color: var(--brand-600);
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
  padding: 0 16px;
}
.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.theme-btn {
  font-size: 18px;
}
.user {
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--text-primary);
  outline: none;
}
.avatar {
  background: var(--brand-600);
  color: #fff;
  font-size: 13px;
}
.main {
  background: var(--bg-page);
  padding: 0;
  overflow-y: auto;
}
</style>
