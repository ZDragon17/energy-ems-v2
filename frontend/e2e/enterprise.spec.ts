import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 企业领域模型与领域能力引擎的菜单可达性回归。
 *
 * <p>V96/V97 的 sys_menu 种子只在 SUPER_ADMIN 角色下可见，菜单路径必须同时
 * 存在于前端路由表，否则点击后落入 NotFound。仅做 URL 直达无法发现该问题。</p>
 */
test.describe('企业领域模型菜单', () => {
  test('侧栏可见「企业领域模型」并落在 /admin/enterprise-models', async ({ page }) => {
    await login(page)
    const group = page.getByRole('menuitem', { name: '系统管理' })
    if (await group.count() > 0) {
      await group.first().click()
    }
    const menu = page.getByText('企业领域模型', { exact: true }).first()
    await expect(menu).toBeVisible()
    await menu.click()
    await page.waitForURL('**/admin/enterprise-models', { timeout: 10_000 })
    await expect(page.getByText('领域字典').first()).toBeVisible()
  })

  test('侧栏可见「领域能力引擎」并落在 /admin/domain-capabilities', async ({ page }) => {
    await login(page)
    const group = page.getByRole('menuitem', { name: '系统管理' })
    if (await group.count() > 0) {
      await group.first().click()
    }
    const menu = page.getByText('领域能力引擎', { exact: true }).first()
    await expect(menu).toBeVisible()
    await menu.click()
    await page.waitForURL('**/admin/domain-capabilities', { timeout: 10_000 })
    await expect(page.getByText('市场清算').first()).toBeVisible()
  })
})
