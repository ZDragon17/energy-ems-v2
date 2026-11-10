import { computed, onMounted, ref } from 'vue'
import { listSites, type Site } from '@/api/site'

/**
 * 报表各 Tab 共用的可见站点下拉数据。
 * 各 Tab 懒挂载后各自取一次（后端按租户/授权过滤，前端不缓存以免越权后残留）。
 */
export function useSiteOptions() {
  const sites = ref<Site[]>([])
  const loading = ref(false)
  const error = ref('')

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const res = await listSites({ pageNum: 1, pageSize: 100 })
      sites.value = res.records ?? res.list ?? []
    } catch (e) {
      error.value = e instanceof Error ? e.message : '站点列表加载失败'
      sites.value = []
    } finally {
      loading.value = false
    }
  }

  const nameMap = computed(() => new Map(sites.value.map((s) => [s.id, s.name])))
  /** 台账里查不到的站点（已被删除/无权限）显示 ID，不留空白 */
  function siteName(id: number | null | undefined): string {
    if (id == null) return '--'
    return nameMap.value.get(id) ?? `站点#${id}`
  }

  onMounted(() => void load())
  return { sites, loading, error, siteName, reload: load }
}
