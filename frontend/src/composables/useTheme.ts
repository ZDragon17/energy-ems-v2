import { ref } from 'vue'

export type Theme = 'light' | 'dark'

const STORAGE_KEY = 'ems_theme'

const theme = ref<Theme>(loadInitial())

function loadInitial(): Theme {
  const saved = localStorage.getItem(STORAGE_KEY)
  if (saved === 'light' || saved === 'dark') return saved
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
}

function apply(next: Theme) {
  // Element Plus dark 方案约定：html.dark 切换官方 css-vars
  document.documentElement.classList.toggle('dark', next === 'dark')
}

/** 全局主题（单例 ref）：layout 头部切换，全站响应式 */
export function useTheme() {
  apply(theme.value)
  return {
    theme,
    isDark: () => theme.value === 'dark',
    toggle() {
      theme.value = theme.value === 'dark' ? 'light' : 'dark'
      localStorage.setItem(STORAGE_KEY, theme.value)
      apply(theme.value)
      // 通知图表重渲染（palette 从 CSS 变量取色，切主题后需重取）
      window.dispatchEvent(new Event('theme-change'))
    }
  }
}
