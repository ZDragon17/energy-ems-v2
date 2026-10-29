import { test, expect } from '@playwright/test'

/**
 * 登录页：填写 admin/admin123 → 跳转 /dashboard → 看到「首页概览」。
 */
test.describe('登录流程', () => {
  test('admin 登录成功并跳转到首页概览', async ({ page }) => {
    await page.goto('/login')

    // 填写账号密码
    await page.fill('input[placeholder="请输入账号"]', 'admin')
    await page.fill('input[placeholder="请输入密码"]', 'admin123')

    // 点击登录按钮
    await page.click('button:has-text("登 录")')

    // 断言跳转到 /dashboard
    await page.waitForURL('**/dashboard', { timeout: 10_000 })
    expect(page.url()).toContain('/dashboard')

    // 断言侧边栏出现「首页概览」菜单项
    await expect(page.locator('.el-menu-item:has-text("首页概览")')).toBeVisible()
  })
})
