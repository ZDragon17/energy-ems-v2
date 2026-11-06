<template>
  <el-menu
    :key="menuKey"
    :default-active="route.path"
    :default-openeds="defaultOpeneds"
    router
    :collapse="collapsed"
    :collapse-transition="false"
    class="menu"
  >
    <template v-for="item in items" :key="item.path">
      <el-sub-menu v-if="item.children?.length" :index="item.path">
        <template #title>
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.title }}</span>
        </template>
        <el-menu-item
          v-for="child in item.children"
          :key="child.path"
          :index="'/' + child.path"
          :disabled="child.locked"
        >
          <template #title>
            <el-icon v-if="child.locked"><Lock /></el-icon>
            <span>{{ child.title }}</span>
          </template>
        </el-menu-item>
      </el-sub-menu>
      <el-menu-item v-else :index="'/' + item.path" :disabled="item.locked">
        <el-icon><component :is="item.icon" /></el-icon>
        <template #title>
          <el-icon v-if="item.locked"><Lock /></el-icon>
          <span>{{ item.title }}</span>
        </template>
      </el-menu-item>
    </template>
  </el-menu>
</template>

<script setup lang="ts">
import { useRoute } from 'vue-router'

/**
 * 侧栏菜单组：只负责渲染一组菜单（图标 + 分组展开 + 授权过期锁定）。
 * 场景菜单与底部「通用」菜单各用一个实例，切换场景时通用区位置不变。
 */
interface SidebarMenuItem {
  path: string
  title: string
  icon: string
  /** 授权过期锁定：菜单禁用（锁图标 + 不可点击），不弹窗提示 */
  locked?: boolean
  children?: Array<{ path: string; title: string; locked?: boolean }>
}

defineProps<{
  items: SidebarMenuItem[]
  collapsed: boolean
  /**
   * 默认展开的分组 index（= 菜单项 path，不带前导 /）。
   * 场景菜单只含一个分组，进入场景时直接展开，避免侧栏只剩一行折叠标题。
   */
  defaultOpeneds?: string[]
  /** 菜单内容标识：切换场景时变化，用于重建 el-menu 让 default-openeds 重新生效 */
  menuKey?: string
}>()

const route = useRoute()
</script>

<style scoped>
.menu {
  border-right: none;
  background: transparent;
  padding: 4px 8px;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: var(--text-secondary);
  --el-menu-hover-bg-color: var(--bg-hover);
  --el-menu-active-color: var(--brand-600);
  --el-menu-item-height: 40px;
}
/* 菜单项胶囊化：左右留边 + 圆角 + 选中浅色底 */
.menu :deep(.el-menu-item),
.menu :deep(.el-sub-menu__title) {
  border-radius: var(--radius-control);
  margin-bottom: 2px;
  transition: background-color 0.16s ease, color 0.16s ease;
}
.menu :deep(.el-menu-item.is-active) {
  background: color-mix(in srgb, var(--brand-600) 10%, transparent);
  font-weight: 600;
}
.menu :deep(.el-sub-menu.is-active > .el-sub-menu__title) {
  color: var(--text-primary);
}
.menu :deep(.el-menu-item.is-active:hover) {
  background: color-mix(in srgb, var(--brand-600) 14%, transparent);
}
</style>
