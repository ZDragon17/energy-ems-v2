import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getPublicWhiteLabel, type WhiteLabel } from '@/api/site'
import { getWhiteLabel, type WhiteLabelConfig } from '@/api/whiteLabel'

/** 默认平台品牌：租户自定义为空或加载失败时恢复，绝不沿用上一租户 */
const DEFAULT_SYSTEM_NAME = '源枢能源管理平台'
/** index.html 默认 favicon：恢复默认时回填（自定义可能是 png/ico，须去掉 svg type 声明） */
const DEFAULT_FAVICON_URL = '/favicon.svg'

type AnyWhiteLabel = Partial<WhiteLabel & WhiteLabelConfig>

/** 动态替换标签页图标：index.html 里写死了 svg 类型，自定义图标可能是 png/ico，故一并去掉 type 声明 */
function applyFavicon(url: string) {
  let link = document.querySelector<HTMLLinkElement>('link[rel~="icon"]')
  if (!link) {
    link = document.createElement('link')
    link.rel = 'icon'
    document.head.appendChild(link)
  }
  link.removeAttribute('type')
  link.href = url
}

export const useAppStore = defineStore('app', () => {
  const systemName = ref(DEFAULT_SYSTEM_NAME)
  const logoUrl = ref('')
  const loginBgUrl = ref('')
  const sidebarCollapsed = ref(false)

  /**
   * 应用白标（空字段一律恢复默认）。
   * 换租户/退出后若某字段为空，必须回落默认而不是保留上一租户的自定义 Logo/背景，
   * 否则会跨账号串品牌（复审 P2-4）。
   */
  function applyWhiteLabel(data?: AnyWhiteLabel) {
    systemName.value = data?.systemName?.trim() ? data.systemName : DEFAULT_SYSTEM_NAME
    logoUrl.value = data?.logoUrl?.trim() ? data.logoUrl : ''
    loginBgUrl.value = data?.loginBgUrl?.trim() ? data.loginBgUrl : ''
    applyFavicon(data?.faviconUrl?.trim() ? data.faviconUrl : DEFAULT_FAVICON_URL)
    document.title = systemName.value
  }

  /** 复位为默认平台品牌（登出/换号先清，防上一租户残留） */
  function resetWhiteLabel() {
    applyWhiteLabel(undefined)
  }

  /** 加载中的请求序号：换号/退出触发的新加载使旧响应失效（竞态守卫） */
  let reqSeq = 0

  /**
   * 加载当前白标：已登录读私有 /api/white-label（会话租户），未登录读公共 /api/white-label/public（平台）。
   * 竞态：快速换号/退出时旧请求响应迟到必须丢弃，避免 A 租户 Logo 覆盖到 B 租户。
   * 失败：复位默认品牌（不沿用上一租户自定义）。
   */
  async function loadWhiteLabel() {
    const seq = ++reqSeq
    const loggedIn = !!localStorage.getItem('ems_token')
    try {
      const data: AnyWhiteLabel = loggedIn ? await getWhiteLabel() : await getPublicWhiteLabel()
      if (seq !== reqSeq) return // 已有更新的加载（换号/退出），丢弃旧响应
      applyWhiteLabel(data)
    } catch {
      if (seq !== reqSeq) return
      resetWhiteLabel()
    }
  }

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
  }

  return {
    systemName,
    logoUrl,
    loginBgUrl,
    sidebarCollapsed,
    loadWhiteLabel,
    resetWhiteLabel,
    toggleSidebar
  }
})
