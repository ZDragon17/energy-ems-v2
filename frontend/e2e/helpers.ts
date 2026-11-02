import { type Page } from '@playwright/test'

/**
 * 以 admin 身份登录并停留在登录后的页面。
 *
 * @param page     Playwright 页面对象
 * @param username 登录名（默认 admin）
 * @param password 密码（默认读环境变量 E2E_ADMIN_PASSWORD，仓库内不存明文）
 */
export async function login(
  page: Page,
  username = 'admin',
  password = process.env.E2E_ADMIN_PASSWORD ?? ''
): Promise<void> {
  if (!password) {
    throw new Error('未提供登录密码：请设置环境变量 E2E_ADMIN_PASSWORD')
  }
  await page.goto('/login')
  await page.fill('input[placeholder="请输入账号"]', username)
  await page.fill('input[placeholder="请输入密码"]', password)
  await page.click('button:has-text("登 录")')
  // 登录成功后跳转到 /dashboard
  await page.waitForURL('**/dashboard', { timeout: 10_000 })
}
