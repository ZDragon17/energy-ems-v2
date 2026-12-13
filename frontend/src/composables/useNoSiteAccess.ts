import { computed } from 'vue'
import { useUserStore } from '@/stores/user'

/**
 * 站点可见性（R7 体验轮）：区分「无数据」与「无站点权限」。
 *
 * - null（超管/未限制）→ 恒 false，页面按正常空态处理
 * - 空数组（未绑定任何站点）→ true：列表页显示「请联系管理员绑定站点」引导，
 *   而不是误导性的「暂无数据」（用户会以为系统坏了）
 * - 非空 → false，正常按数据为空处理
 */
export function useNoSiteAccess() {
  const userStore = useUserStore()
  const noSiteAccess = computed(() => {
    const ids = userStore.userInfo.visibleSiteIds
    return Array.isArray(ids) && ids.length === 0
  })
  return { noSiteAccess }
}
