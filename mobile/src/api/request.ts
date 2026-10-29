/**
 * uni.request 统一封装
 * - baseURL 可配置：开发环境 http://localhost:8080/api
 * - 自动携带 token
 * - 401 跳转登录
 */

// #ifdef H5
const BASE_URL = import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080/api'
// #endif
// #ifndef H5
const BASE_URL = 'http://localhost:8080/api'
// #endif

export interface ApiResponse<T = unknown> {
  code: number
  message: string
  data: T
}

export interface RequestOptions {
  url: string
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE'
  data?: Record<string, unknown>
  header?: Record<string, string>
  /** 是否携带 token，默认 true */
  auth?: boolean
}

const TOKEN_KEY = 'access_token'

export function getToken(): string {
  return uni.getStorageSync(TOKEN_KEY) || ''
}

export function setToken(token: string) {
  uni.setStorageSync(TOKEN_KEY, token)
}

export function clearToken() {
  uni.removeStorageSync(TOKEN_KEY)
}

export function request<T = unknown>(options: RequestOptions): Promise<T> {
  const { url, method = 'GET', data = {}, header = {}, auth = true } = options

  return new Promise((resolve, reject) => {
    const finalHeader: Record<string, string> = {
      'Content-Type': 'application/json',
      ...header
    }

    if (auth) {
      const token = getToken()
      if (token) {
        finalHeader.Authorization = `Bearer ${token}`
      }
    }

    uni.request({
      url: `${BASE_URL}${url}`,
      method,
      data,
      header: finalHeader,
      success: (res) => {
        const body = res.data as ApiResponse<T>

        // HTTP 层错误
        if (res.statusCode === 401) {
          clearToken()
          uni.showToast({ title: '登录已过期，请重新登录', icon: 'none' })
          uni.reLaunch({ url: '/src/pages/login/login' })
          reject(new Error('unauthorized'))
          return
        }
        if (res.statusCode < 200 || res.statusCode >= 300) {
          uni.showToast({ title: `请求失败 ${res.statusCode}`, icon: 'none' })
          reject(new Error(`http ${res.statusCode}`))
          return
        }

        // 业务层约定：code === 0 为成功
        if (body && typeof body === 'object' && 'code' in body) {
          if (body.code === 0) {
            resolve(body.data)
          } else {
            uni.showToast({ title: body.message || '业务错误', icon: 'none' })
            reject(new Error(body.message || 'business error'))
          }
        } else {
          // 后端直接返回数据体
          resolve(body as unknown as T)
        }
      },
      fail: (err) => {
        uni.showToast({ title: '网络异常，请稍后重试', icon: 'none' })
        reject(err)
      }
    })
  })
}

export default request
