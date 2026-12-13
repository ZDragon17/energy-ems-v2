import { onActivated, onDeactivated, onUnmounted, ref, type Ref } from 'vue'

export interface PageDataState<T> {
  data: Ref<T | null>
  loading: Ref<boolean>
  /** 接口失败置位：页面渲染错误态 + 重试按钮，禁止静默回退 mock */
  error: Ref<string>
  reload: () => Promise<void>
}

/**
 * 页面级数据加载标准姿势：loading / error / data 三态显式化。
 * 取代旧页面 `catch { /* use mock *\/ }` 的静默假数据模式（A6 硬伤）。
 */
export function usePageData<T>(fetcher: () => Promise<T>): PageDataState<T> {
  // 手写浅 ref 绕开 UnwrapRef 对泛型 T 的深度解包（T 可能是数组/对象复合类型）
  const data = ref(null) as Ref<T | null>
  const loading = ref(false)
  const error = ref('')
  // 复审 F-2：序号守卫——快速切换站点/日期区间时「后发先至」，慢响应不再覆盖新数据；
  // 组件卸载后丢弃响应（对齐 components/ai/useSiteScopedLoad 的标准实现）
  let seq = 0

  async function reload() {
    const mine = ++seq
    loading.value = true
    error.value = ''
    try {
      const result = await fetcher()
      if (mine === seq) data.value = result
    } catch (e) {
      if (mine !== seq) return
      error.value = e instanceof Error ? e.message : '加载失败，请稍后重试'
    } finally {
      if (mine === seq) loading.value = false
    }
  }

  onUnmounted(() => {
    seq++
  })

  void reload()
  return { data, loading, error, reload }
}

/**
 * 轮询管理：自动清理（组件卸载 / 页面隐藏 / keep-alive 切走时暂停），防泄漏。
 * 返回 stop 句柄；intervalMs 下限 3s 防误用打爆后端。
 * keep-alive 缓存页切走不触发 onUnmounted，必须靠 onDeactivated 暂停轮询。
 */
export function usePolling(fn: () => void, intervalMs: number) {
  const period = Math.max(intervalMs, 3000)
  let timer: ReturnType<typeof setInterval> | null = null
  let stopped = false

  function onVisibility() {
    if (document.hidden) {
      pause()
    } else if (!stopped) {
      resume()
    }
  }

  function resume() {
    if (timer === null && !stopped) {
      timer = setInterval(fn, period)
    }
  }

  function pause() {
    if (timer !== null) {
      clearInterval(timer)
      timer = null
    }
  }

  document.addEventListener('visibilitychange', onVisibility)
  resume()

  // 非 keep-alive 页面这两个钩子不触发，注册无副作用
  onActivated(() => {
    if (!document.hidden) {
      resume()
    }
  })
  onDeactivated(() => pause())

  onUnmounted(() => {
    stopped = true
    pause()
    document.removeEventListener('visibilitychange', onVisibility)
  })

  return { stop: () => { stopped = true; pause() } }
}
