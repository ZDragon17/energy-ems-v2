/**
 * uni.request 统一封装
 * - H5 默认走相对路径 /api，由 vite dev proxy 转发到后端 8081（同源，免 CORS）
 * - 小程序没有代理能力，必须用绝对地址（默认 http://localhost:8081/api）
 * - 两端都可用 VITE_API_BASE_URL 覆盖（如部署到真实域名时）
 * - 自动携带 Authorization: Bearer <token>
 * - 401（HTTP 状态码或信封 code）清 token 并跳登录
 */

let BASE_URL = import.meta.env.VITE_API_BASE_URL || ''
// #ifdef H5
BASE_URL = BASE_URL || '/api'
// #endif
// #ifndef H5
BASE_URL = BASE_URL || 'http://localhost:8081/api'
// #endif

/** 后端 Result 约定 code=0 为成功；兼容部分网关风格的 200 */
const SUCCESS_CODES = [0, 200]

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
/** 登录返回的角色列表，用于界面提示是否有策略下发权限（真正鉴权在后端） */
export const ROLES_KEY = 'user_roles'

/** 把 catch 到的未知错误转成可展示文案 */
export function errMsg(e: unknown): string {
  return e instanceof Error ? e.message : String(e)
}

export function getToken(): string {
  return uni.getStorageSync(TOKEN_KEY) || ''
}

export function setToken(token: string) {
  uni.setStorageSync(TOKEN_KEY, token)
}

export function clearToken() {
  uni.removeStorageSync(TOKEN_KEY)
}
let redirecting = false

/** 登录态失效：清本地态并回登录页（后端 Sa-Token 失效时返回 HTTP 401 + 信封 code 401） */
function handleUnauthorized(reject: (e: Error) => void, silent = false) {
  clearToken()
  uni.removeStorageSync(ROLES_KEY)
  reject(new Error('登录已过期，请重新登录'))
  // 复审 M2-01：并发请求（首页 5 路同发）过期时各自 toast+reLaunch 会风暴，单飞守卫
  if (redirecting) return
  redirecting = true
  if (!silent) uni.showToast({ title: '登录已过期，请重新登录', icon: 'none' })
  uni.reLaunch({
    url: '/pages/login/login',
    complete: () => {
      redirecting = false
    }
  })
}

/** 无令牌时本地短路：冷启动先渲染首页的几路请求不再打后端 401 噪音 */
function noSession(reject: (e: Error) => void) {
  handleUnauthorized(reject, true)
}


export function request<T = unknown>(options: RequestOptions): Promise<T> {
  const { url, method = 'GET', data = {}, header = {}, auth = true } = options

  return new Promise((resolve, reject) => {
    const finalHeader: Record<string, string> = {
      'Content-Type': 'application/json',
      ...header
    }

    // 服务端幂等键：写请求重放（弱网重试/代理重发）不会重复执行
    if (method !== 'GET' && !finalHeader['Idempotency-Key']) {
      finalHeader['Idempotency-Key'] = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 14)}`
    }

    if (auth && !getToken()) {
      noSession(reject)
      return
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

        const hasEnvelope = !!body && typeof body === 'object' && 'code' in body

        if (res.statusCode === 401 || (hasEnvelope && body.code === 401)) {
          handleUnauthorized(reject)
          return
        }
        if (res.statusCode < 200 || res.statusCode >= 300) {
          // 优先透出后端 message，页面据此展示错误态
          const msg = hasEnvelope && body.message ? body.message : `请求失败（HTTP ${res.statusCode}）`
          reject(new Error(msg))
          return
        }

        // 业务错误不在这里 toast：由页面决定以错误态还是弹窗展示，避免重复提示
        if (hasEnvelope) {
          if (SUCCESS_CODES.includes(body.code)) {
            resolve(body.data)
          } else {
            reject(new Error(body.message || `业务错误（code ${body.code}）`))
          }
        } else {
          // 后端直接返回数据体
          resolve(body as unknown as T)
        }
      },
      fail: (err) => {
        reject(new Error(`网络异常：${err?.errMsg || '无法连接服务器'}`))
      }
    })
  })
}

export default request
