import { onBeforeUnmount, ref, type Ref } from 'vue'
import { AiBusinessError } from '@/api/ai'

export interface SiteScopedLoad<T> {
  data: Ref<T | null>
  loading: Ref<boolean>
  /** 业务类错误（台账未配置等）：卡片内展示引导 */
  bizError: Ref<string>
  /** 网络/服务类故障：卡片内展示重试 */
  failError: Ref<string>
  load: (siteId: number | null) => Promise<void>
}

/**
 * 按站点加载并保证"后发先至"安全：每次 load 递增序号，旧请求返回时序号不匹配即丢弃；
 * 组件卸载后同样丢弃，避免写已销毁组件的状态。
 * 不用 AbortController：取消会走 request.ts 的错误分支弹出"请求失败(network)"全局提示。
 */
export function useSiteScopedLoad<T>(
  fetcher: (siteId: number) => Promise<T>
): SiteScopedLoad<T> {
  const data = ref(null) as Ref<T | null>
  const loading = ref(false)
  const bizError = ref('')
  const failError = ref('')
  let seq = 0

  async function load(siteId: number | null) {
    const mine = ++seq
    data.value = null
    bizError.value = ''
    failError.value = ''
    if (siteId == null) {
      loading.value = false
      return
    }
    loading.value = true
    try {
      const result = await fetcher(siteId)
      if (mine === seq) data.value = result
    } catch (e) {
      if (mine !== seq) return
      if (e instanceof AiBusinessError) {
        bizError.value = e.message
      } else {
        failError.value = e instanceof Error ? e.message : '加载失败，请稍后重试'
      }
    } finally {
      if (mine === seq) loading.value = false
    }
  }

  onBeforeUnmount(() => {
    seq++
  })

  return { data, loading, bizError, failError, load }
}
