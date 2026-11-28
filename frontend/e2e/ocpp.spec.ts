import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * V93 OCPP 管理页菜单可达性回归：
 * 路由 admin/ocpp 早已注册，但 sys_menu 缺 C 节点时 menuPaths 不含该路径，
 * 路由守卫 canAccess() 会裁掉页面。本用例以 SUPER_ADMIN 直证「菜单可见 + 点击可达」。
 */
test.describe('OCPP 管理页菜单可达', () => {
  test('侧栏菜单可见且点击后落在 /admin/ocpp', async ({ page }) => {
    await login(page)
    const systemGroup = page.getByRole('menuitem', { name: '系统管理' })
    await expect(systemGroup).toBeVisible()
    await systemGroup.click()
    const menu = page.getByText(/充电桩\(OCPP\)|充电桩（OCPP/, { exact: false }).first()
    await expect(menu).toBeVisible()
    await menu.click()
    await page.waitForURL('**/admin/ocpp', { timeout: 10_000 })
    // 路由 meta.title 用半角 (OCPP)，页眉用全角（OCPP 2.0.1），正则兼容。
    await expect(page.getByText(/充电桩（OCPP 2\.0\.1）/)).toBeVisible()
  })
})
