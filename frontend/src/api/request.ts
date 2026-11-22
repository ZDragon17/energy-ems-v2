import axios, {
  type AxiosInstance,
  type AxiosResponse,
  type InternalAxiosRequestConfig
} from 'axios'
import { ElMessage } from 'element-plus'
import { buildDedupKey } from '@/utils/requestKey'

const TOKEN_KEY = 'ems_token'

/** 会话失效提示跨页面重载传递：硬跳 /login 会重载页面，提示须落在登录页读取 */
export const SESSION_EXPIRED_FLAG = 'ems_session_expired'
let sessionExpiring = false

/**
 * 会话失效统一处理：清 token → 落一次性标记 → 硬跳登录页。
 * 提示不在本函数弹：location 跳转会重载页面，DOM 里的 toast 随即被销毁（实测 401 时用户看不到任何原因），
 * 故改为标记 + 登录页消费。已在登录页时不重载，直接提示。
 */
function expireSession(): void {
  localStorage.removeItem(TOKEN_KEY)
  // 复审 F-04：与 stores/user.ts logout 清理口径对齐——用户/菜单快照残留会让
  // 重登前被场景记忆等代码读到脏数据
  localStorage.removeItem('ems_user')
  localStorage.removeItem('ems_menu_paths')
  localStorage.removeItem('ems_menu_tree')
  if (window.location.pathname === '/login') {
    ElMessage.error('登录已过期，请重新登录')
    return
  }
  if (sessionExpiring) {
    return
  }
  sessionExpiring = true
  try {
    sessionStorage.setItem(SESSION_EXPIRED_FLAG, '1')
  } catch {
    // 存储不可用（隐私模式）时降级为无提示跳转
  }
  window.location.href = '/login'
}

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

// ---- 写操作防重复提交（吸收云捷EMS 拦截器思路）----
// 写请求（POST/PUT/DELETE/PATCH）在「在途」或「完成后 1s 内」的重复调用被静默拒绝：
// 防双击重复建单/重复下发。GET 不去重（轮询与多组件同接口是合法并发）。
// FormData（文件上传）不参与去重。重复请求以 { __dedup: true } 拒绝，
// 响应拦截器识别后不再弹错误提示（调用方 catch 到的是普通 rejected promise）。
const DEDUP_METHODS = new Set(['post', 'put', 'delete', 'patch'])
const DEDUP_WINDOW_MS = 1000
const inFlightWrites = new Set<string>()
const lastCompletedAt = new Map<string, number>()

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
    // 重新登录后拿到新 token 即视为新会话：解除上一次失效锁，避免再次过期时不跳转
    sessionExpiring = false
    config.headers.Authorization = `Bearer ${token}`
  }
  // X-Trace-Id 透传：后端 TraceIdFilter 支持上游 traceId 并在响应头回写同值，
  // 用户报障时前端请求 ID 与后端日志可直接关联
  const traceId = globalThis.crypto?.randomUUID?.().replace(/-/g, '')
  if (traceId) {
    config.headers['X-Trace-Id'] = traceId
  }
  const method = (config.method || 'get').toLowerCase()
  if (DEDUP_METHODS.has(method) && !(config.data instanceof FormData)) {
    const key = buildDedupKey(method, config.url || '', config.params, config.data)
    const now = Date.now()
    const lastDone = lastCompletedAt.get(key) ?? 0
    if (inFlightWrites.has(key) || now - lastDone < DEDUP_WINDOW_MS) {
      // 静默拒绝重复：不带 config（response 拦截器无从清理，也不需要）
      return Promise.reject({ __dedup: true, message: '重复请求已拦截' })
    }
    inFlightWrites.add(key)
    // 服务端幂等键：传输层重放（代理/网关重试、调用方沿用同一 config 重发）不会重复执行；
    // 已显式设置时（调用方要跨重试复用同一个键）不覆盖
    if (!config.headers['Idempotency-Key'] && traceId) {
      config.headers['Idempotency-Key'] = traceId
    }
    // key 挂到 config 上，响应拦截器据此释放
    ;(config as { __dedupKey?: string }).__dedupKey = key
  }
  return config
})

function releaseDedup(config?: InternalAxiosRequestConfig) {
  const key = (config as { __dedupKey?: string } | undefined)?.__dedupKey
  if (key) {
    inFlightWrites.delete(key)
    lastCompletedAt.set(key, Date.now())
    // 防字典无限增长（复审 P2-6）：超阈值时清扫窗口外的陈旧记录
    if (lastCompletedAt.size > 256) {
      const now = Date.now()
      for (const [k, t] of lastCompletedAt) {
        if (now - t > DEDUP_WINDOW_MS) {
          lastCompletedAt.delete(k)
        }
      }
    }
  }
}

interface Envelope {
  code: number
  message?: string
}

/** 业务拒绝与未收到可判定答复的网络故障使用不同的错误类型。 */
export class ApiResponseError extends Error {
  constructor(readonly code: number, message: string) {
    super(message)
  }
}

/** 从响应体取 { code, message } 信封；Blob 体（导出接口）先按 JSON 解析。非信封返回 null（如网关的 HTML 错误页） */
async function readEnvelope(data: unknown): Promise<Envelope | null> {
  let raw = data
  if (typeof Blob !== 'undefined' && data instanceof Blob) {
    try {
      raw = JSON.parse(await data.text())
    } catch {
      return null
    }
  }
  if (raw && typeof raw === 'object' && typeof (raw as Envelope).code === 'number') {
    return raw as Envelope
  }
  return null
}

/** 优先使用服务端响应 ID：开启 OTel 后服务端 ID 可能与浏览器生成的 ID 不同。 */
function responseTrace(response?: AxiosResponse, config?: InternalAxiosRequestConfig): string | undefined {
  const id = response?.headers?.['x-trace-id'] ?? response?.headers?.['X-Trace-Id'] ??
    config?.headers?.['X-Trace-Id'] ?? response?.config?.headers?.['X-Trace-Id']
  return typeof id === 'string' && /^[a-zA-Z0-9._-]{1,64}$/.test(id) ? id : undefined
}

/** 预期 4xx 保留原提示；服务器故障附报障编号，包括普通信封和导出错误。 */
function rejectEnvelope(code: number, message?: string, traceId?: string): Promise<never> {
  if (code >= 500 && traceId) {
    message = `${message || '请求失败'} trace=${traceId}`
  }
  if (code === 401) {
    expireSession()
    return Promise.reject(new ApiResponseError(code, message || 'Error'))
  }
  if (code === 403) {
    ElMessage.error(message || '无权限')
    return Promise.reject(new ApiResponseError(code, message || '无权限'))
  }
  toastError(message || '请求失败')
  console.error('API Error:', message)
  return Promise.reject(new ApiResponseError(code, message || 'Error'))
}

service.interceptors.response.use(
  (response: AxiosResponse) => {
    releaseDedup(response.config)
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
          return rejectEnvelope(parsed.code ?? 500, parsed.message || '导出失败', responseTrace(response))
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
      return rejectEnvelope(data.code, data.message, responseTrace(response))
    }
    return data
  },
  async (error) => {
    // 防重复提交拦截的静默拒绝：不弹提示（双击场景弹窗反而是噪音）
    if (error && (error as { __dedup?: boolean }).__dedup) {
      return Promise.reject(error)
    }
    releaseDedup(error?.config)
    // 后端错误现在带真实 HTTP 状态码，同时 body 仍是 { code, message } 信封：优先取后端原文
    const env = await readEnvelope(error.response?.data)
    if (env) {
      return rejectEnvelope(env.code, env.message, responseTrace(error.response, error.config))
    }
    const status = error.response?.status
    if (status === 401) {
      expireSession()
      return Promise.reject(error)
    }
    // HTTP 403：越权访问，统一提示（防御分支，正常走上面的业务码路径）
    if (status === 403) {
      ElMessage.error('无权限')
      return Promise.reject(error)
    }
    // HTTP 4xx/5xx：统一提示（401/403 已在上面分支处理）；附 traceId 供报障关联后端日志
    const traceId = responseTrace(error.response, error.config)
    toastError(`请求失败(${status ?? 'network'})${traceId ? ` trace=${traceId}` : ''}`)
    console.error('Request Error:', status, error.message)
    return Promise.reject(error)
  }
)

export default service
