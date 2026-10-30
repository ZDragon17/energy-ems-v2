import axios, {
  type AxiosInstance,
  type AxiosResponse,
  type InternalAxiosRequestConfig
} from 'axios'
import { ElMessage } from 'element-plus'

const TOKEN_KEY = 'ems_token'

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
    // 二进制下载类接口直接返回 blob
    if (response.config.responseType === 'blob') {
      return response.data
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
      // 开发阶段先静默错误，不弹提示，避免一堆内部错误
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
    // 开发阶段静默404和500错误，不弹提示
    console.error('Request Error:', status, error.message)
    return Promise.reject(error)
  }
)

export default service
