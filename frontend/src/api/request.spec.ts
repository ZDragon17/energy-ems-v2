import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AxiosAdapter, AxiosResponse, InternalAxiosRequestConfig } from 'axios'
import { AxiosError } from 'axios'

const { errorToast } = vi.hoisted(() => ({ errorToast: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { error: errorToast } }))

import service, { ApiResponseError, SESSION_EXPIRED_FLAG } from './request'

/** 用自定义 adapter 代替网络：直接返回给定响应，走真实拦截器链 */
function respond(data: unknown, status = 200, headers: AxiosResponse['headers'] = {}): AxiosAdapter {
  return async (config: InternalAxiosRequestConfig) => {
    const res: AxiosResponse = { data, status, statusText: '', headers, config }
    if (status >= 400) {
      throw new AxiosError('fail', String(status), config, null, res)
    }
    return res
  }
}

describe('request 拦截器', () => {
  // 节流时间戳是模块级状态：每个用例把时钟推进 10s，越过 2s 窗口互不干扰
  let clock = Date.now()
  beforeEach(() => {
    localStorage.clear()
    errorToast.mockClear()
    sessionStorage.clear()
    clock += 10_000
    vi.setSystemTime(clock)
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('请求头带 Bearer token', async () => {
    localStorage.setItem('ems_token', 'tk-1')
    let auth: unknown
    await service.get('/x', {
      adapter: async (config) => {
        auth = config.headers.Authorization
        return { data: { code: 0, data: 1 }, status: 200, statusText: '', headers: {}, config }
      }
    })
    expect(auth).toBe('Bearer tk-1')
  })

  it('code=0/200 拆信封返回 data', async () => {
    await expect(service.get('/x', { adapter: respond({ code: 0, data: { a: 1 } }) })).resolves.toEqual({ a: 1 })
    await expect(service.get('/x', { adapter: respond({ code: 200, data: [1] }) })).resolves.toEqual([1])
  })

  it('业务码 409 拒绝并提示后端原文', async () => {
    const msg = '方案已参与计费，不可修改计费内容'
    await expect(service.post('/x', {}, { adapter: respond({ code: 409, message: msg }) })).rejects.toThrow(msg)
    expect(errorToast).toHaveBeenCalledWith(msg)
  })

  it('业务码 401 清 token 并落会话过期标记（提示移交登录页）', async () => {
    localStorage.setItem('ems_token', 'tk-1')
    await expect(service.get('/x', { adapter: respond({ code: 401, message: 'expired' }) })).rejects.toThrow()
    expect(localStorage.getItem('ems_token')).toBeNull()
    // 拦截器内的 toast 会被 location 跳转引发的页面重载吞掉，改为一次性标记由登录页展示
    expect(sessionStorage.getItem(SESSION_EXPIRED_FLAG)).toBe('1')
    expect(errorToast).not.toHaveBeenCalled()
  })

  it('无信封的响应原样返回', async () => {
    await expect(service.get('/x', { adapter: respond('plain') })).resolves.toBe('plain')
  })

  it('HTTP 500 提示状态码', async () => {
    await expect(service.get('/x', { adapter: respond(null, 500) })).rejects.toBeInstanceOf(AxiosError)
    // 5xx 提示附 trace=（X-Trace-Id 关联后端日志），前缀固定
    expect(errorToast).toHaveBeenCalledWith(expect.stringMatching(/^请求失败\(500\)( trace=[0-9a-f]+)?$/))
  })

  it.each([
    { status: 200, blob: false },
    { status: 500, blob: false },
    { status: 200, blob: true },
    { status: 503, blob: true }
  ])('系统错误展示服务端 traceId（HTTP $status，blob=$blob）', async ({ status, blob }) => {
    const serverId = 'a123456789abcdef0123456789abcdef'
    const envelope = { code: 500, message: '服务暂不可用' }
    const json = JSON.stringify(envelope)
    const data = blob
      ? Object.assign(new Blob([json], { type: 'application/json' }), { text: async () => json })
      : envelope
    const message = `服务暂不可用 trace=${serverId}`
    await expect(service.get('/server-failure', {
      responseType: blob ? 'blob' : 'json',
      adapter: respond(data, status, { 'x-trace-id': serverId })
    })).rejects.toThrow(message)
    expect(errorToast).toHaveBeenCalledWith(message)
  })

  it('系统错误响应缺少追踪头时保留可用的请求编号', async () => {
    const traceId = 'client-request-12345'
    await expect(service.get('/headerless-failure', {
      adapter: async (config) => {
        config.headers['X-Trace-Id'] = traceId
        return { data: { code: 500, message: '系统异常' }, status: 200, statusText: '', headers: {}, config }
      }
    })).rejects.toThrow(`系统异常 trace=${traceId}`)
    expect(errorToast).toHaveBeenCalledWith(`系统异常 trace=${traceId}`)
  })

  it('HTTP 409 的业务拒绝保留业务码与后端原文', async () => {
    const msg = '站点绑定正在被其他人修改，请刷新后重试'
    const rejection = service.post('/x', {}, {
      adapter: respond({ code: 409, message: msg }, 409, { 'x-trace-id': 'expected-business-id' })
    }).catch((error: unknown) => error)
    const error = await rejection
    expect(error).toBeInstanceOf(ApiResponseError)
    expect(error).toMatchObject({ code: 409, message: msg })
    expect(errorToast).toHaveBeenCalledWith(msg)
  })

  it('HTTP 401 + 信封：清 token 落过期标记且不弹提示', async () => {
    localStorage.setItem('ems_token', 'tk-1')
    await expect(
      service.get('/x', { adapter: respond({ code: 401, message: '未登录或登录已过期' }, 401) })
    ).rejects.toThrow('未登录或登录已过期')
    expect(localStorage.getItem('ems_token')).toBeNull()
    expect(sessionStorage.getItem(SESSION_EXPIRED_FLAG)).toBe('1')
    expect(errorToast).not.toHaveBeenCalled()
  })

  it('HTTP 403 + 信封：提示后端文案', async () => {
    await expect(
      service.get('/x', { adapter: respond({ code: 403, message: '平台管理功能仅平台方可用' }, 403) })
    ).rejects.toThrow('平台管理功能仅平台方可用')
    expect(errorToast).toHaveBeenCalledWith('平台管理功能仅平台方可用')
  })

  it('HTTP 错误的 Blob 响应体（导出失败）按 JSON 信封解析', async () => {
    const json = JSON.stringify({ code: 422, message: '导出范围无数据' })
    // jsdom 的 Blob 没有 text()（浏览器有）：补一个等价实现
    const blob = Object.assign(new Blob([json], { type: 'application/json' }), { text: async () => json })
    await expect(
      service.get('/x', { responseType: 'blob', adapter: respond(blob, 422) })
    ).rejects.toThrow('导出范围无数据')
    expect(errorToast).toHaveBeenCalledWith('导出范围无数据')
  })

  it('HTTP 502 非信封体（网关 HTML 页）退回状态码提示', async () => {
    await expect(service.get('/x', { adapter: respond('<html>Bad Gateway</html>', 502) })).rejects.toBeInstanceOf(AxiosError)
    expect(errorToast).toHaveBeenCalledWith(expect.stringMatching(/^请求失败\(502\)/))
  })

  it('2s 内连续失败只提示一次', async () => {
    await expect(service.get('/x', { adapter: respond({ code: 500, message: 'a' }) })).rejects.toThrow()
    await expect(service.get('/x', { adapter: respond({ code: 500, message: 'b' }) })).rejects.toThrow()
    expect(errorToast).toHaveBeenCalledTimes(1)
  })

  // ---- 写操作防重复提交（吸收云捷EMS 拦截器思路）----
  it('写请求完成后 1s 内的重复调用被静默拒绝，不弹错误提示', async () => {
    await expect(service.post('/dedup', { a: 1 }, { adapter: respond({ code: 0, data: 1 }) })).resolves.toBe(1)
    const second = service.post('/dedup', { a: 1 }, { adapter: respond({ code: 0, data: 2 }) })
    await expect(second).rejects.toMatchObject({ __dedup: true })
    expect(errorToast).not.toHaveBeenCalled()
    // 窗口过后放行
    clock += 2_000
    vi.setSystemTime(clock)
    await expect(service.post('/dedup', { a: 1 }, { adapter: respond({ code: 0, data: 3 }) })).resolves.toBe(3)
  })

  it('在途未完成的写请求拒绝并发重复，完成后释放', async () => {
    let release!: (v: AxiosResponse) => void
    let capturedConfig!: InternalAxiosRequestConfig
    const first = service.post('/inflight', {}, {
      adapter: (config) => new Promise((resolve) => {
        capturedConfig = config
        release = resolve
      })
    })
    await expect(service.post('/inflight', {}, { adapter: respond({ code: 0 }) }))
      .rejects.toMatchObject({ __dedup: true })
    release({ data: { code: 0, data: 'ok' }, status: 200, statusText: '', headers: {}, config: capturedConfig })
    await expect(first).resolves.toBe('ok')
  })

  it('GET 不去重（轮询/多组件并发是合法场景）', async () => {
    const adapter = respond({ code: 0, data: 1 })
    await expect(Promise.all([service.get('/poll', { adapter }), service.get('/poll', { adapter })]))
      .resolves.toEqual([1, 1])
  })

  it('参数键序不同视为同一请求（稳定序列化）', async () => {
    await expect(service.post('/order', { a: 1, b: 2 }, { adapter: respond({ code: 0 }) })).resolves.toBeUndefined()
    await expect(service.post('/order', { b: 2, a: 1 }, { adapter: respond({ code: 0 }) }))
      .rejects.toMatchObject({ __dedup: true })
  })

  it('写请求带 Idempotency-Key，GET 不带；已显式设置的不覆盖', async () => {
    const seen: Record<string, unknown> = {}
    const capture = (name: string): AxiosAdapter => async (config) => {
      seen[name] = config.headers['Idempotency-Key']
      return { data: { code: 0 }, status: 200, statusText: '', headers: {}, config }
    }
    await service.post('/idem-a', { n: 1 }, { adapter: capture('post') })
    await service.get('/idem-a', { adapter: capture('get') })
    await service.post('/idem-b', { n: 2 }, { adapter: capture('explicit'), headers: { 'Idempotency-Key': 'fixed-key-123' } })
    expect(String(seen.post)).toMatch(/^[A-Za-z0-9_-]{8,64}$/)
    expect(seen.get).toBeUndefined()
    expect(seen.explicit).toBe('fixed-key-123')
  })
})
