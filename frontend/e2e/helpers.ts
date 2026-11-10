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
  await page.fill('input[placeholder="账号"]', username)
  await page.fill('input[placeholder="密码"]', password)
  await page.click('button:has-text("登 录")')
  // admin 登录后落 /platform（平台概览优先分流；redirect 参数优先的语义见 Login.vue）
  await page.waitForURL('**/platform', { timeout: 10_000 })
}
