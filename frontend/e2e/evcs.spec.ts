import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 充电桩监控：登录后 8 个充电桩卡片渲染。
 *
 * 注：ChargerMonitor.vue 当前使用本地 mock 数据（固定 8 张卡片），
 * 路由 /evcs/chargers 需在 router/index.ts 中注册后本测试方可访问。
 */
test.describe('充电桩监控', () => {
  test('充电桩页面渲染 8 个充电桩卡片', async ({ page }) => {
    await login(page)

    await page.goto('/evcs/chargers')

    // .charger-card 为充电桩卡片根节点（ChargerMonitor.vue 中 v-for 渲染 8 个）
    const cards = page.locator('.charger-card')
    await expect(cards).toHaveCount(8)

    // 断言每张卡片显示充电桩编号 CD-01 ~ CD-08
    await expect(cards.first()).toContainText('CD-01')
    await expect(cards.nth(7)).toContainText('CD-08')
  })
})
