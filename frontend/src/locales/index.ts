import { ref, computed } from 'vue'
import zhCn from './zh-CN'
import en from './en'

export type Locale = 'zh-CN' | 'en'

/** 语言包注册表：新增语言在此登记即可（M4.5 i18n 基座） */
const PACKAGES: Record<Locale, Record<string, string>> = {
  'zh-CN': zhCn,
  en,
}

const STORAGE_KEY = 'ems.locale'

const current = ref<Locale>(loadInitial())

/** 当前语言（响应式，供入口/组件联动） */
export { current as locale }

function loadInitial(): Locale {
  const saved = localStorage.getItem(STORAGE_KEY)
  if (saved && saved in PACKAGES) {
    return saved as Locale
  }
  return navigator.language.startsWith('zh') ? 'zh-CN' : 'en'
}

/**
 * 翻译函数：key 命中当前语言包返回译文，未命中回退中文包，再未命中返回 key 本身
 * （线上漏译不至于显示空白，key 即兜底文案）。
 */
export function t(key: string, params?: Record<string, string | number>): string {
  const pack = PACKAGES[current.value] ?? PACKAGES['zh-CN']
  let text = pack[key] ?? PACKAGES['zh-CN'][key] ?? key
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      text = text.split(`{${k}}`).join(String(v))
    }
  }
  return text
}

/** 切换语言（持久化） */
export function setLocale(locale: Locale) {
  if (!(locale in PACKAGES)) {
    return
  }
  current.value = locale
  localStorage.setItem(STORAGE_KEY, locale)
}

export function useI18n() {
  return {
    t,
    locale: computed(() => current.value),
    setLocale,
    locales: Object.keys(PACKAGES) as Locale[],
  }
}
