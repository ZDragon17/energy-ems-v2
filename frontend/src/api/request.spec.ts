import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AxiosAdapter, AxiosResponse, InternalAxiosRequestConfig } from 'axios'
import { AxiosError } from 'axios'

const { errorToast } = vi.hoisted(() => ({ errorToast: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { error: errorToast } }))

import service from './request'

/** 用自定义 adapter 代替网络：直接返回给定响应，走真实拦截器链 */
function respond(data: unknown, status = 200): AxiosAdapter {
  return async (config: InternalAxiosRequestConfig) => {
    const res: AxiosResponse = { data, status, statusText: '', headers: {}, config }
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
    vi.useFakeTimers({ toFake: ['Date'] })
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

  it('业务码 401 清 token 并提示重新登录', async () => {
    localStorage.setItem('ems_token', 'tk-1')
    await expect(service.get('/x', { adapter: respond({ code: 401, message: 'expired' }) })).rejects.toThrow()
    expect(localStorage.getItem('ems_token')).toBeNull()
    expect(errorToast).toHaveBeenCalledWith('登录已过期，请重新登录')
  })

  it('无信封的响应原样返回', async () => {
    await expect(service.get('/x', { adapter: respond('plain') })).resolves.toBe('plain')
  })

  it('HTTP 500 提示状态码', async () => {
    await expect(service.get('/x', { adapter: respond(null, 500) })).rejects.toBeInstanceOf(AxiosError)
    expect(errorToast).toHaveBeenCalledWith('请求失败(500)')
  })

  it('2s 内连续失败只提示一次', async () => {
    await expect(service.get('/x', { adapter: respond({ code: 500, message: 'a' }) })).rejects.toThrow()
    await expect(service.get('/x', { adapter: respond({ code: 500, message: 'b' }) })).rejects.toThrow()
    expect(errorToast).toHaveBeenCalledTimes(1)
  })
})
