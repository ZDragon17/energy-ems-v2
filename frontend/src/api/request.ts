import axios, {
  type AxiosInstance,
  type AxiosResponse,
  type InternalAxiosRequestConfig
} from 'axios'
import { ElMessage } from 'element-plus'

const TOKEN_KEY = 'ems_token'

/** 错误提示节流：列表页多请求同时失败时只弹一条（2s 窗口） */
let lastErrToastAt = 0
function toastError(message: string) {
  const now = Date.now()
  if (now - lastErrToastAt < 2000) {
    return
  }
  lastErrToastAt = now
  ElMessage.error(message)
}

// 响应拦截器已拆 { code, message, data } 信封，调用方拿到的是 payload 本身；
// 分页接口后端返回 records/list 两种字段风格（兼容 MyBatis-Plus IPage 与自定义分页）
export interface PageResult<T> {
  records?: T[]
  list?: T[]
  total?: number
}

const service: AxiosInstance = axios.create({
  baseURL: '/api',
  timeout: 15000
})

service.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  const token = localStorage.getItem(TOKEN_KEY)
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

service.interceptors.response.use(
  (response: AxiosResponse) => {
    if (response.config.responseType === 'blob') {
      const blob = response.data as Blob
      // 导出失败时后端仍返回 JSON 错误信封：直接存盘会把错误信息写成 .xlsx，
      // 这里解析并按业务错误抛出（走下方统一的 401/403/提示分支语义）
      if (blob && blob.type && blob.type.includes('application/json')) {
        return blob.text().then((text) => {
          let parsed: { code?: number; message?: string } = {}
          try {
            parsed = JSON.parse(text) as { code?: number; message?: string }
          } catch {
            parsed = {}
          }
          const message = parsed.message || '导出失败'
          if (parsed.code === 401) {
            localStorage.removeItem(TOKEN_KEY)
            ElMessage.error('登录已过期，请重新登录')
            if (window.location.pathname !== '/login') {
              window.location.href = '/login'
            }
          } else {
            toastError(message)
            console.error('Blob API Error:', parsed.code, message)
          }
          return Promise.reject(new Error(message))
        })
      }
      return blob
    }
    const data = response.data
    // 兼容 { code, message, data } 信封
    if (data && typeof data === 'object' && 'code' in data) {
      if (data.code === 0 || data.code === 200) {
        return data.data
      }
      // 业务码 401：登录态失效（后端全局异常处理器返回 HTTP 200 + 业务码），清 token 跳登录页
      if (data.code === 401) {
        localStorage.removeItem(TOKEN_KEY)
        ElMessage.error('登录已过期，请重新登录')
        if (window.location.pathname !== '/login') {
          window.location.href = '/login'
        }
        return Promise.reject(new Error(data.message || 'Error'))
      }
      // 业务码 403：越权访问，统一提示
      if (data.code === 403) {
        ElMessage.error(data.message || '无权限')
        return Promise.reject(new Error(data.message || '无权限'))
      }
      // 其余业务错误：统一提示（页面可自行 catch 做额外处理）
      toastError(data.message || '请求失败')
      console.error('API Error:', data.message)
      return Promise.reject(new Error(data.message || 'Error'))
    }
    return data
  },
  (error) => {
    const status = error.response?.status
    if (status === 401) {
      localStorage.removeItem(TOKEN_KEY)
      ElMessage.error('登录已过期，请重新登录')
      if (window.location.pathname !== '/login') {
        window.location.href = '/login'
      }
      return Promise.reject(error)
    }
    // HTTP 403：越权访问，统一提示（防御分支，正常走上面的业务码路径）
    if (status === 403) {
      ElMessage.error('无权限')
      return Promise.reject(error)
    }
    // HTTP 4xx/5xx：统一提示（401/403 已在上面分支处理）
    toastError(`请求失败(${status ?? 'network'})`)
    console.error('Request Error:', status, error.message)
    return Promise.reject(error)
  }
)

export default service
