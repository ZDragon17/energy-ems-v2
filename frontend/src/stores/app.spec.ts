import { beforeEach, describe, expect, it, vi, type Mock } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { getPublicWhiteLabel } from '@/api/site'
import { getWhiteLabel } from '@/api/whiteLabel'
import { useAppStore } from '@/stores/app'

vi.mock('@/api/site', () => ({ getPublicWhiteLabel: vi.fn() }))
vi.mock('@/api/whiteLabel', () => ({ getWhiteLabel: vi.fn() }))

const pub = getPublicWhiteLabel as unknown as Mock
const priv = getWhiteLabel as unknown as Mock

function faviconHref(): string {
  return document.querySelector<HTMLLinkElement>('link[rel~="icon"]')?.getAttribute('href') ?? ''
}

/** 手工构造可控 promise，用于验证迟到响应被丢弃 */
function deferred<T>() {
  let resolve!: (v: T) => void
  let reject!: (e: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

describe('app store 白标加载（登录私有 / 匿名公共 / 竞态 / 空字段）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    pub.mockReset()
    priv.mockReset()
    document.title = ''
  })

  it('匿名（无 token）走公共白标，不读私有', async () => {
    pub.mockResolvedValue({ systemName: '平台白标', logoUrl: 'https://p/logo.png', faviconUrl: 'https://p/f.ico' })
    priv.mockImplementation(() => {
      throw new Error('匿名不应调用私有接口')
    })
    const app = useAppStore()
    await app.loadWhiteLabel()
    expect(priv).not.toHaveBeenCalled()
    expect(pub).toHaveBeenCalledTimes(1)
    expect(app.systemName).toBe('平台白标')
    expect(app.logoUrl).toBe('https://p/logo.png')
    expect(faviconHref()).toBe('https://p/f.ico')
  })

  it('已登录（有 token）走私有白标，不读公共', async () => {
    localStorage.setItem('ems_token', 'tk')
    priv.mockResolvedValue({ systemName: '客户A', logoUrl: 'https://a/logo.png', loginBgUrl: 'https://a/bg.png' })
    const app = useAppStore()
    await app.loadWhiteLabel()
    expect(pub).not.toHaveBeenCalled()
    expect(priv).toHaveBeenCalledTimes(1)
    expect(app.systemName).toBe('客户A')
    expect(app.loginBgUrl).toBe('https://a/bg.png')
  })

  it('换租户时上一租户空字段恢复默认，不串品牌', async () => {
    localStorage.setItem('ems_token', 'tk')
    const app = useAppStore()
    // 先以租户 A 加载自定义品牌
    priv.mockResolvedValueOnce({ systemName: '客户A', logoUrl: 'https://a/logo.png', faviconUrl: 'https://a/f.ico' })
    await app.loadWhiteLabel()
    expect(app.logoUrl).toBe('https://a/logo.png')
    // 切到租户 B：B 未配 logo/背景（空字段）→ 必须回落默认，不残留 A 的 Logo
    priv.mockResolvedValueOnce({ systemName: '客户B', logoUrl: '', loginBgUrl: '', faviconUrl: '' })
    await app.loadWhiteLabel()
    expect(app.systemName).toBe('客户B')
    expect(app.logoUrl).toBe('')
    expect(app.loginBgUrl).toBe('')
    expect(faviconHref()).toBe('/favicon.svg')
  })

  it('加载失败时复位默认品牌，不沿用上一租户自定义', async () => {
    localStorage.setItem('ems_token', 'tk')
    const app = useAppStore()
    priv.mockResolvedValueOnce({ systemName: '客户A', logoUrl: 'https://a/logo.png' })
    await app.loadWhiteLabel()
    expect(app.logoUrl).toBe('https://a/logo.png')
    // 下一次私有接口失败（网络抖动）→ 回默认，不能残留 A 的 Logo
    priv.mockRejectedValueOnce(new Error('network'))
    await app.loadWhiteLabel()
    expect(app.logoUrl).toBe('')
    expect(app.systemName).toBe('源枢能源管理平台')
    expect(faviconHref()).toBe('/favicon.svg')
  })

  it('换号时迟到的旧响应被丢弃（竞态守卫）', async () => {
    const stale = deferred<Record<string, string>>()
    pub.mockImplementationOnce(() => stale.promise)
    const app = useAppStore()
    // 调用 A：匿名公共白标，尚未返回
    const pA = app.loadWhiteLabel()
    // 期间用户完成登录（token 落库）→ 触发调用 B：私有白标，先返回
    localStorage.setItem('ems_token', 'tk')
    priv.mockResolvedValueOnce({ systemName: '客户B', logoUrl: 'https://b/logo.png' })
    const pB = app.loadWhiteLabel()
    await pB
    // 旧调用 A（平台公共白标）此时才迟到返回 → 必须被丢弃，不能覆盖 B 的品牌
    stale.resolve({ systemName: '平台白标', logoUrl: 'https://p/logo.png' })
    await pA
    expect(app.systemName).toBe('客户B')
    expect(app.logoUrl).toBe('https://b/logo.png')
  })
})
