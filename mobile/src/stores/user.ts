import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { loginApi, getMeApi, logoutApi, type UserInfo } from '@/api/auth'
import { setToken, clearToken, getToken, ROLES_KEY } from '@/api/request'

const EMPTY_USER: UserInfo = { id: 0, username: '' }

/** 与后端 SaCheckRole(value = {"SUPER_ADMIN", "admin"}) 一致，仅用于界面提示 */
const ADMIN_ROLES = ['SUPER_ADMIN', 'admin']

export const useUserStore = defineStore('user', () => {
  const token = ref<string>(getToken())
  const userInfo = ref<UserInfo>({ ...EMPTY_USER })
  // 角色只在登录响应里返回（/auth/me 不带），故持久化以便刷新后仍能提示权限
  const roles = ref<string[]>(uni.getStorageSync(ROLES_KEY) || [])

  const isAdmin = computed(() => roles.value.some((r) => ADMIN_ROLES.includes(r)))

  async function login(username: string, password: string) {
    const res = await loginApi({ username, password })
    token.value = res.token
    setToken(res.token)
    userInfo.value = res.user
    roles.value = res.roles || []
    uni.setStorageSync(ROLES_KEY, roles.value)
    return res
  }

  async function fetchProfile() {
    const info = await getMeApi()
    userInfo.value = info
    return info
  }

  async function logout() {
    try {
      await logoutApi()
    } catch (e) {
      // 即使接口失败也要清理本地态
      console.warn('logout api error', e)
    }
    token.value = ''
    userInfo.value = { ...EMPTY_USER }
    roles.value = []
    uni.removeStorageSync(ROLES_KEY)
    clearToken()
  }

  /** 手机号脱敏：138****1234 */
  function maskPhone(phone?: string): string {
    if (!phone || phone.length < 7) return phone || ''
    return phone.replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2')
  }

  return { token, userInfo, roles, isAdmin, login, fetchProfile, logout, maskPhone }
})
