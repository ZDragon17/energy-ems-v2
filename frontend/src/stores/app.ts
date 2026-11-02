import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getPublicWhiteLabel } from '@/api/site'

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
  const systemName = ref('工商业能源管理系统')
  const logoUrl = ref('')
  const loginBgUrl = ref('')
  const sidebarCollapsed = ref(false)

  async function loadWhiteLabel() {
    try {
      const data = await getPublicWhiteLabel()
      if (data?.systemName) systemName.value = data.systemName
      if (data?.logoUrl) logoUrl.value = data.logoUrl
      if (data?.loginBgUrl) loginBgUrl.value = data.loginBgUrl
      if (data?.faviconUrl) applyFavicon(data.faviconUrl)
      document.title = systemName.value
    } catch {
      /* 拉取失败使用默认值 */
    }
  }

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
  }

  return { systemName, logoUrl, loginBgUrl, sidebarCollapsed, loadWhiteLabel, toggleSidebar }
})
