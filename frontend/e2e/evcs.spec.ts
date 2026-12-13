import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 充电桩监控：卡片数量与内容跟随真实接口 /api/dashboard/chargers。
 * （旧断言"固定 8 张 CD-01~CD-08 卡片"是 mock 时代遗留，数据源 DB 化后失效）
 */
test.describe('充电桩监控', () => {
  test('充电桩卡片数量与接口返回一致且渲染状态', async ({ page }) => {
    await login(page)

    const [response] = await Promise.all([
      page.waitForResponse((res) => new URL(res.url()).pathname === '/api/dashboard/chargers'
        && res.request().method() === 'GET'),
      page.goto('/evcs/chargers')
    ])

    // 卡片根节点（ChargerMonitor.vue 中 v-for 渲染）
    const cards = page.locator('.charger-card')

    expect(response.ok(), 'chargers 接口应 200').toBeTruthy()
    const { data: chargers } = (await response.json()) as { data: Array<{ name: string }> }
    expect(chargers.length, '演示库应含充电桩').toBeGreaterThan(0)

    await expect(cards).toHaveCount(chargers.length)
    // 每张卡渲染真实桩名与状态胶囊（不编造 CD-xx 编号）
    await expect(cards.first()).toContainText(chargers[0].name)
    await expect(cards.first().locator('.s-tag')).toBeVisible()
  })
})
