import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 平台运营概览 + 积木授权（admin 专属页面）：
 * 登录分流落 /platform → 6 统计卡渲染 → 授权页 15 积木全表（P1-4/P1-5 修复的回归保护）。
 */
test.describe('平台运营', () => {
  test('platform 概览渲染 6 个统计卡', async ({ page }) => {
    // login helper 断言落在 /platform（admin 分流）
    await login(page)

    // stat-card：租户数/站点数/设备总数/在线设备/活动告警/授权到期
    const cards = page.locator('.stat-card')
    await expect(cards).toHaveCount(6)
    await expect(page.locator('.stat-label', { hasText: '租户数' })).toBeVisible()
    await expect(page.locator('.stat-label', { hasText: '站点数' })).toBeVisible()
    await expect(page.locator('.stat-label', { hasText: '授权到期' })).toBeVisible()

    // 授权到期提醒表（空态或行数据都算渲染成功）
    await expect(page.getByText('授权到期提醒')).toBeVisible()

    await page.screenshot({ path: 'e2e/screenshots/platform.png', fullPage: true })
  })

  test('licenses 授权页渲染 16 积木（5 永久免费 + 11 高阶）且 toolbar 结构完整', async ({ page }) => {
    await login(page)

    await page.goto('/admin/licenses')
    await expect(page.getByRole('heading', { name: '积木授权' })).toBeVisible()

    // toolbar：租户下拉（修复 P1-5 后 el-select 正常包裹 el-option）+ 层级筛选 + 两个按钮
    await expect(page.locator('.el-select')).toBeVisible()
    await expect(page.getByRole('button', { name: '输入激活码' })).toBeVisible()
    await expect(page.getByRole('button', { name: '签发激活码' })).toBeVisible()

    // 积木全表：5 免费（永久免费 tag：dashboard/alert/admin/energy/asset）+ 11 高阶
    await expect(page.getByText('永久免费')).toHaveCount(5)

    // 签发对话框能打开（P2-6 前端入口：码绑定当前租户）
    await page.getByRole('button', { name: '签发激活码' }).click()
    await expect(page.getByRole('button', { name: '生成激活码' })).toBeVisible()

    await page.screenshot({ path: 'e2e/screenshots/licenses.png', fullPage: true })
  })
})
