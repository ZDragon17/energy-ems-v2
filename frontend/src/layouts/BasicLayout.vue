<template>
  <el-container class="layout">
    <el-aside :width="appStore.sidebarCollapsed ? '64px' : '220px'" class="aside">
      <div class="logo">
        <img v-if="appStore.logoUrl" :src="appStore.logoUrl" class="logo-img" alt="logo" />
        <span v-if="!appStore.sidebarCollapsed" class="logo-text">{{ appStore.systemName }}</span>
      </div>
      <el-menu
        :default-active="route.path"
        router
        :collapse="appStore.sidebarCollapsed"
        class="menu"
        background-color="#1f2d3d"
        text-color="#cfd8dc"
        active-text-color="#409eff"
      >
        <template v-for="item in menuItems" :key="item.path">
          <el-sub-menu v-if="item.children && item.children.length" :index="item.path">
            <template #title>
              <el-icon><component :is="item.icon" /></el-icon>
              <span>{{ item.title }}</span>
            </template>
            <el-menu-item v-for="child in item.children" :key="child.path" :index="'/' + child.path">
              <el-icon><component :is="child.icon" /></el-icon>
              <template #title>{{ child.title }}</template>
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item v-else :index="'/' + item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <template #title>{{ item.title }}</template>
          </el-menu-item>
        </template>
      </el-menu>
    </el-aside>

    <el-container>
      <el-header class="header">
        <el-button text @click="appStore.toggleSidebar()">
          <el-icon :size="20">
            <Expand v-if="appStore.sidebarCollapsed" />
            <Fold v-else />
          </el-icon>
        </el-button>
        <div class="header-right">
          <el-dropdown @command="handleCommand">
            <span class="user">
              <el-icon><User /></el-icon>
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
        <router-view v-slot="{ Component, route }">
          <keep-alive>
            <component :is="Component" v-if="route.meta.keepAlive" :key="route.name" />
          </keep-alive>
          <component :is="Component" v-if="!route.meta.keepAlive" :key="route.name" />
        </router-view>
      </el-main>
      <footer v-if="appStore.copyright" class="footer">{{ appStore.copyright }}</footer>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useAppStore } from '@/stores/app'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const appStore = useAppStore()

onMounted(() => {
  appStore.loadWhiteLabel()
})

const menuItems = computed(() => {
  const modules = userStore.modules
  const has = (code: string) => modules.includes(code)

  const base: Array<{
    path: string
    title: string
    icon: string
    children?: Array<{ path: string; title: string; icon: string }>
  }> = []

  // 首页概览（所有模块默认都有）
  if (has('dashboard')) {
    base.push({ path: 'dashboard', title: '首页概览', icon: 'Odometer' })
  }

  // 工商储模块
  if (has('storage')) {
    base.push({ path: 'strategy/energy-storage', title: '储能策略', icon: 'Battery' })
  }
  if (has('energy')) {
    base.push({ path: 'energy/analysis', title: '能耗分析', icon: 'TrendCharts' })
  }
  if (has('revenue')) {
    base.push({ path: 'revenue/report', title: '收益报表', icon: 'Money' })
  }
  if (has('alert')) {
    base.push({ path: 'alert/center', title: '告警中心', icon: 'Bell' })
  }

  // 光储充模块
  if (has('evcs')) {
    base.push({
      path: 'evcs',
      title: '光储充',
      icon: 'Lightning',
      children: [
        { path: 'evcs/dashboard', title: '光储充概览', icon: 'Odometer' },
        { path: 'evcs/chargers', title: '充电桩监控', icon: 'Odometer' },
        { path: 'evcs/storage', title: '储能管理', icon: 'Battery' },
        { path: 'evcs/revenue', title: '光储充营收', icon: 'Money' }
      ]
    })
  }

  // VPP模块
  if (has('vpp')) {
    base.push({
      path: 'vpp',
      title: '虚拟电厂',
      icon: 'Connection',
      children: [
        { path: 'vpp/signing', title: '签约管理', icon: 'Document' },
        { path: 'vpp/dispatch', title: '调度记录', icon: 'VideoPlay' },
        { path: 'vpp/settlement', title: '收益结算', icon: 'Money' }
      ]
    })
  }

  // 后台管理（admin角色 + admin模块）
  if (userStore.isAdmin && has('admin')) {
    base.push(
      { path: 'admin/sites', title: '站点管理', icon: 'OfficeBuilding' },
      {
        path: 'admin/devices-group',
        title: '设备管理',
        icon: 'Monitor',
        children: [
          { path: 'admin/devices', title: '设备列表', icon: 'Monitor' },
          { path: 'wizard/device', title: '设备接入向导', icon: 'Aim' }
        ]
      },
      { path: 'admin/users', title: '用户管理', icon: 'User' },
      { path: 'admin/operation-logs', title: '操作日志', icon: 'Document' }
    )
  }
  return base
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
  background: #1f2d3d;
  transition: width 0.2s;
  overflow: hidden;
}
.logo {
  height: 60px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: #fff;
  overflow: hidden;
}
.logo-img {
  width: 28px;
  height: 28px;
}
.logo-text {
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
}
.menu {
  border-right: none;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #fff;
  border-bottom: 1px solid #e6e8eb;
}
.header-right {
  display: flex;
  align-items: center;
}
.user {
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: 4px;
}
.main {
  background: #f4f6f9;
  padding: 16px;
}
.footer {
  text-align: center;
  color: #909399;
  font-size: 12px;
  padding: 8px 0;
}
</style>
