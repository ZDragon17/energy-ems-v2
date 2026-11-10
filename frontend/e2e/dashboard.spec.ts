import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 首页概览：登录后 4 个 StatCard 指标卡应渲染，并截图留存。
 */
test.describe('首页概览', () => {
  test('dashboard 渲染 4 个指标卡片', async ({ page }) => {
    await login(page)

    await page.goto('/dashboard')

    // MetricCard 根节点带 .metric 类，共 4 个指标
    const cards = page.locator('.stat-card')
    await expect(cards).toHaveCount(4)

    // 断言 4 个指标标签都出现
    await expect(page.locator('.stat-card .stat-label', { hasText: '今日收益' })).toBeVisible()
    await expect(page.locator('.stat-card .stat-label', { hasText: '变压器负荷' })).toBeVisible()
    await expect(page.locator('.stat-card .stat-label', { hasText: '储能 SOC' })).toBeVisible()
    await expect(page.locator('.stat-card .stat-label', { hasText: '今日充电量' })).toBeVisible()

    // 截图
    await page.screenshot({ path: 'e2e/screenshots/dashboard.png', fullPage: true })
  })
})
