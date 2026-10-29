import { defineStore } from 'pinia'
import { ref } from 'vue'
import { loginApi, getProfileApi, logoutApi } from '@/api/auth'
import { setToken, clearToken, getToken } from '@/api/request'

interface UserState {
  id: string
  nickname: string
  phone: string
  avatar: string
}

export const useUserStore = defineStore('user', () => {
  const token = ref<string>(getToken())
  const userInfo = ref<UserState>({
    id: '',
    nickname: '',
    phone: '',
    avatar: ''
  })

  async function login(phone: string, password: string) {
    const res = await loginApi({ phone, password })
    token.value = res.token
    setToken(res.token)
    userInfo.value = {
      id: res.user.id,
      nickname: res.user.nickname,
      phone: res.user.phone,
      avatar: res.user.avatar || ''
    }
    return res
  }

  async function fetchProfile() {
    const info = await getProfileApi()
    userInfo.value = {
      id: info.id,
      nickname: info.nickname,
      phone: info.phone,
      avatar: info.avatar || ''
    }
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
    userInfo.value = { id: '', nickname: '', phone: '', avatar: '' }
    clearToken()
  }

  /** 手机号脱敏：138****1234 */
  function maskPhone(phone: string): string {
    if (!phone || phone.length < 7) return phone
    return phone.replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2')
  }

  return { token, userInfo, login, fetchProfile, logout, maskPhone }
})
