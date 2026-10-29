import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 告警中心：表格渲染 → 点第一条「确认」→ 状态变为「已确认」。
 *
 * 前置条件：数据库中至少有一条 status=active 的告警记录（可由 TelemetryAlertFlowIT 产生）。
 */
test.describe('告警中心', () => {
  test('确认第一条告警后状态变为已确认', async ({ page }) => {
    await login(page)

    await page.goto('/alert/center')

    // 断言表格存在
    await expect(page.locator('.el-table')).toBeVisible()

    // 等待至少一条可确认的告警行（「确认」按钮在 active 状态下可用）
    const firstAckButton = page.locator('.el-table__body button:has-text("确认")').first()
    await expect(firstAckButton).toBeVisible({ timeout: 10_000 })

    // 第一行当前状态文本（应为「活动」）
    const firstRow = page.locator('.el-table__body tr').first()
    await expect(firstRow).toContainText('活动')

    // 点击「确认」
    await firstAckButton.click()

    // 断言状态变为「已确认」
    await expect(firstRow).toContainText('已确认')
  })
})
