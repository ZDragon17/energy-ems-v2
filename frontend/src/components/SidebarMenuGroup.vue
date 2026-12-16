<template>
  <el-menu
    :key="menuKey"
    :default-active="activePath"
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
          :index="child.path"
          :disabled="child.locked"
        >
          <template #title>
            <el-icon v-if="child.locked"><Lock /></el-icon>
            <span>{{ child.title }}</span>
          </template>
        </el-menu-item>
      </el-sub-menu>
      <el-menu-item v-else :index="item.path" :disabled="item.locked">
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
import { computed } from 'vue'
import { useRoute } from 'vue-router'

/**
 * 侧栏菜单：按菜单树渲染（目录 → 页面，图标 + 分组展开 + 授权过期锁定）。
 * 菜单项 path 一律是带前导 / 的完整路由路径（目录无页面时用目录自身的 path 作 index）。
 */
interface SidebarMenuItem {
  path: string
  title: string
  icon: string
  /** 授权过期锁定：菜单禁用（锁图标 + 不可点击），不弹窗提示 */
  locked?: boolean
  children?: Array<{ path: string; title: string; locked?: boolean }>
}

const props = withDefaults(
  defineProps<{
    items: SidebarMenuItem[]
    collapsed: boolean
    /**
     * 高亮的菜单路径。详情页（站点详情/设备详情）不在菜单里，由布局传入所属列表页路径，
     * 让用户在侧栏始终看得到「我在哪一组」。
     */
    activePath?: string
    /** 默认展开的分组 path：当前页面所在的分组直接展开，避免进页面后侧栏不知在哪 */
    defaultOpeneds?: string[]
    /** 菜单内容标识：菜单变化时重建 el-menu，让 default-openeds 重新生效 */
    menuKey?: string
  }>(),
  { activePath: undefined, defaultOpeneds: () => [], menuKey: undefined }
)

const route = useRoute()
// 未传 activePath 时按当前路由高亮
const activePath = computed(() => props.activePath ?? route.path)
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
