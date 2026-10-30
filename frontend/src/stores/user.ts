import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { login as apiLogin, logout as apiLogout } from '@/api/auth'

const TOKEN_KEY = 'ems_token'
const USER_KEY = 'ems_user'

interface UserInfo {
  username: string
  role: string
  nickname?: string
  modules?: string[]
}
function readUserInfo(): UserInfo {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) || '{}')
  } catch {
    return {} as UserInfo
  }
}

export const useUserStore = defineStore('user', () => {
  const token = ref<string>(localStorage.getItem(TOKEN_KEY) || '')
  const userInfo = ref<UserInfo>(readUserInfo())

  const role = computed(() => userInfo.value.role || '')
  const isAdmin = computed(() => role.value === 'admin')
  const modules = computed(() => userInfo.value.modules || [])

  async function login(username: string, password: string) {
    const res = await apiLogin({ username, password }) as any
    token.value = res.token
    // 角色以登录响应的 roles 为准（后端 StpInterface 数据源），保留 user.id===1 兜底兼容旧后端
    const user = res.user || {}
    const roles: string[] = res.roles || []
    const userRole = roles.includes('SUPER_ADMIN') || roles.includes('admin') || user.id === 1
      ? 'admin'
      : 'user'
    userInfo.value = {
      username: user.username,
      role: userRole,
      nickname: user.nickname,
      modules: res.modules || []
    }
    localStorage.setItem(TOKEN_KEY, res.token)
    localStorage.setItem(USER_KEY, JSON.stringify(userInfo.value))
  }

  async function logout() {
    try {
      await apiLogout()
    } catch {
      /* ignore network error on logout */
    }
    token.value = ''
    userInfo.value = {} as UserInfo
    localStorage.removeItem(TOKEN_KEY)
    localStorage.removeItem(USER_KEY)
  }

  return { token, userInfo, role, isAdmin, modules, login, logout }
})
