import { type Page } from '@playwright/test'

/**
 * 以 admin 身份登录并停留在登录后的页面。
 *
 * @param page     Playwright 页面对象
 * @param username 登录名（默认 admin）
 * @param password 密码（默认 admin123）
 */
export async function login(
  page: Page,
  username = 'admin',
  password = 'admin123'
): Promise<void> {
  await page.goto('/login')
  await page.fill('input[placeholder="请输入账号"]', username)
  await page.fill('input[placeholder="请输入密码"]', password)
  await page.click('button:has-text("登 录")')
  // 登录成功后跳转到 /dashboard
  await page.waitForURL('**/dashboard', { timeout: 10_000 })
}
