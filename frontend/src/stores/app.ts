import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getPublicWhiteLabel } from '@/api/site'

export const useAppStore = defineStore('app', () => {
  const systemName = ref('工商业能源管理系统')
  const logoUrl = ref('')
  const copyright = ref('')
  const sidebarCollapsed = ref(false)

  async function loadWhiteLabel() {
    try {
      const data = await getPublicWhiteLabel()
      if (data?.systemName) systemName.value = data.systemName
      if (data?.logoUrl) logoUrl.value = data.logoUrl
      if (data?.copyright) copyright.value = data.copyright
      document.title = systemName.value
    } catch {
      /* 拉取失败使用默认值 */
    }
  }

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value
  }

  return { systemName, logoUrl, copyright, sidebarCollapsed, loadWhiteLabel, toggleSidebar }
})
