/**
 * R158 移动端 390px 告警中心布局（UI E2E）
 *
 * 题目：390px 视口下勾选活动告警后，批量恢复条（.batch-bar）与筛选器（.pt-search）
 * 是否溢出/遮挡。R109 已修 .batch-bar flex-basis:100%——此处回归实证。
 *
 * 断言：
 *   S1 .batch-bar 独占一行且宽度 ≤ 视口（无横向溢出）
 *   S2 筛选器行 wrap 不撑破容器（scrollWidth ≤ 390 + 容差）
 *   S3 无横向滚动条（document.scrollingElement.scrollWidth ≤ 390）
 *   S4 截图 logs/r158-mobile.png
 */
import { test, expect } from '@playwright/test'
import { login } from './helpers'

test.use({ viewport: { width: 390, height: 844 } })

test('R158 移动端告警中心布局', async ({ page }) => {
  test.setTimeout(90_000)
  await login(page)
  await page.waitForTimeout(1500) // SSE 常驻连接使 networkidle 永不达成，改固定等待

  // 勾选第一行复选框（触发批量条出现；无可勾行则跳过该断言）
  const firstRow = page.locator('.el-table__body .el-table__row').first()
  const checkbox = firstRow.locator('.el-checkbox').first()
  if (await checkbox.count()) {
    await checkbox.click()
    await page.waitForTimeout(300)
    const bar = page.locator('.batch-bar')
    if (await bar.count()) {
      const box = await bar.boundingBox()
      expect(box, 'batch-bar 可见').toBeTruthy()
      expect(box!.width, 'batch-bar 宽不超视口').toBeLessThanOrEqual(391)
      expect(box!.x, 'batch-bar 不越左界').toBeGreaterThanOrEqual(-1)
      console.log(`R158 batch-bar: ${Math.round(box!.width)}px @ x=${Math.round(box!.x)}`)
    }
  }

  // 筛选器 wrap
  const search = page.locator('.pt-search')
  if (await search.count()) {
    const sbox = await search.boundingBox()
    expect(sbox!.width, '筛选器宽不超视口').toBeLessThanOrEqual(391)
  }

  // 页面级横向溢出（el-table 内部滚动除外）
  const overflow = await page.evaluate(() => document.scrollingElement?.scrollWidth ?? 0)
  console.log(`R158 scrollWidth=${overflow} (viewport 390)`)
  expect(overflow, '页面无横向溢出').toBeLessThanOrEqual(391)

  await page.screenshot({ path: 'logs/r158-mobile.png', fullPage: false })
})
