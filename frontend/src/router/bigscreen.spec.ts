import { describe, expect, it } from 'vitest'
import { canAccess, type UserStore } from './index'
import type { RouteRecordRaw } from 'vue-router'

/** /bigscreen 路由 meta（大屏运行态入口） */
const bigscreenMeta = { module: 'bigscreen', title: '数据大屏' } as RouteRecordRaw['meta']

type StoreInput = Pick<UserStore, 'isAdmin' | 'isSuperAdmin' | 'modules' | 'menuPaths' | 'menuPathsReady'>

function storeOf(s: Partial<StoreInput>): UserStore {
  return {
    isAdmin: false,
    isSuperAdmin: false,
    modules: [],
    menuPaths: [],
    menuPathsReady: false,
    ...s
  } as UserStore
}

/**
 * 大屏可达性（批次 C）：正常 / 未授权 / 过期 / 撤销 四态。
 * canAccess 保留严格守卫——模块天花板 + 后端可见路径交集，不因特殊页放宽。
 */
describe('canAccess /bigscreen 大屏路由守卫', () => {
  it('正常：开通大屏且后端已下发派生路径 → 放行', () => {
    const s = storeOf({
      isAdmin: true,
      modules: ['dashboard', 'bigscreen'],
      menuPaths: ['/dashboard', '/bigscreen'],
      menuPathsReady: true
    })
    expect(canAccess(bigscreenMeta, s, '/bigscreen')).toBe(true)
  })

  it('未授权：租户未开通 bigscreen 模块（模块天花板）→ 拒绝', () => {
    const s = storeOf({
      isAdmin: true,
      modules: ['dashboard'],
      menuPaths: ['/dashboard'],
      menuPathsReady: true
    })
    expect(canAccess(bigscreenMeta, s, '/bigscreen')).toBe(false)
  })

  it('过期：租户续费到期后会话/登录刷新已把 bigscreen 从 modules 剔除 → 拒绝', () => {
    // 过期由后端 modules 快照与派生路径双重剔除（与 TenantModuleProvider.expiredModules 同口径）；
    // 前端 canAccess 只看 modules 是否含 bigscreen，机制同「未授权」，语义为「已购但到期」
    const s = storeOf({
      isAdmin: true,
      modules: ['dashboard'],
      menuPaths: ['/dashboard'],
      menuPathsReady: true
    })
    expect(canAccess(bigscreenMeta, s, '/bigscreen')).toBe(false)
  })

  it('菜单未 ready（首登拉取失败）→ 由菜单层兜底放行，不误锁 404', () => {
    const s = storeOf({
      isAdmin: true,
      modules: ['dashboard', 'bigscreen'],
      menuPaths: [],
      menuPathsReady: false
    })
    // 未 ready 时不按 menuPaths 裁剪（canAccess 既有语义：信息不足放宽）
    expect(canAccess(bigscreenMeta, s, '/bigscreen')).toBe(true)
  })

  it('超管 + 持有设计器路径 → 放行运行态（设计器是大屏能力的平台锚点）', () => {
    const s = storeOf({
      isAdmin: true,
      isSuperAdmin: true,
      modules: ['admin', 'bigscreen'],
      menuPaths: ['/admin/dashboard-designer'],
      menuPathsReady: true
    })
    // 超管侧栏「数据大屏」按钮直达运行态（五轮交互实测：旧版守卫误拦、按钮永远弹回）。
    // 后端 API 仍有模块门兜底，此处仅为前端不误拦；设计器路径是同一能力的授权锚点
    expect(canAccess(bigscreenMeta, s, '/bigscreen')).toBe(true)
  })
})

