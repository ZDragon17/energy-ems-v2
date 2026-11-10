import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 充电桩监控：卡片数量与内容跟随真实接口 /api/dashboard/chargers。
 * （旧断言"固定 8 张 CD-01~CD-08 卡片"是 mock 时代遗留，数据源 DB 化后失效）
 */
test.describe('充电桩监控', () => {
  test('充电桩卡片数量与接口返回一致且渲染状态', async ({ page }) => {
    await login(page)

    await page.goto('/evcs/chargers')

    // 卡片根节点（ChargerMonitor.vue 中 v-for 渲染）
    const cards = page.locator('.charger-card')

    // 以页面上下文内带 token 的接口返回为准（与页面同一数据源）
    const expected = await page.evaluate(async () => {
      const token = localStorage.getItem('ems_token')
      const r = await fetch('/api/dashboard/chargers', {
        headers: token ? { Authorization: `Bearer ${token}` } : {}
      })
      if (!r.ok) return { ok: false as const, count: -1, firstName: '' }
      const b = await r.json()
      const list = Array.isArray(b?.data) ? (b.data as Array<{ name?: string }>) : null
      return {
        ok: true as const,
        count: list?.length ?? -1,
        firstName: list?.[0]?.name ?? ''
      }
    })
    // 接口必须成功且返回数组：鉴权失效/500 时不允许"0 张卡也通过"（复审意见）
    expect(expected.ok, 'chargers 接口应 200').toBeTruthy()
    expect(expected.count, 'chargers 接口应返回数组（演示库含种子充电桩）').toBeGreaterThan(0)

    await expect(cards).toHaveCount(expected.count)
    // 每张卡渲染真实桩名与状态胶囊（不编造 CD-xx 编号）
    await expect(cards.first()).toContainText(expected.firstName)
    await expect(cards.first().locator('.s-tag')).toBeVisible()
  })
})
