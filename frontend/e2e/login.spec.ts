import { test, expect } from '@playwright/test'

/**
 * 登录页：填写 admin → 跳转 /platform（平台概览优先分流）→ 看到「平台概览」。
 */
test.describe('登录流程', () => {
  test('admin 登录成功并跳转到平台概览', async ({ page }) => {
    await page.goto('/login')

    // 填写账号密码（密码统一走 E2E_ADMIN_PASSWORD，与 helpers 同源）
    const password = process.env.E2E_ADMIN_PASSWORD ?? ''
    if (!password) throw new Error('未提供登录密码：请设置环境变量 E2E_ADMIN_PASSWORD')
    await page.fill('input[placeholder="账号"]', 'admin')
    await page.fill('input[placeholder="密码"]', password)

    // 点击登录按钮
    await page.click('button:has-text("登 录")')

    // 断言跳转到 /platform（admin 角色平台概览优先分流）
    await page.waitForURL('**/platform', { timeout: 10_000 })
    expect(page.url()).toContain('/platform')

    // 断言侧边栏出现「平台概览」菜单项（选中态）
    await expect(page.locator('.el-menu-item:has-text("平台概览")')).toBeVisible()
  })
})
