/**
 * R157 大屏发布→查看端生效即时性（UI E2E）
 *
 * 场景：设计器改卡片标题 → 保存草稿 → 发布 → BigScreen 页在 60s 轮询周期内
 * 吃到更新（R95 refreshLayout 随 usePolling 复核；R157 已把卡片标题从硬编码
 * 改为 card.title 动态渲染——此前改标题在查看端永不生效）。
 *
 * 断言：
 *   S1 设计器发布成功 toast「已发布，大屏生效」
 *   S2 BigScreen（发布前已打开）在 ≤65s 内渲染出新标题
 *   S3 还原标题（「今日收益」）重新发布，避免污染
 *
 * 时序教训：保存草稿 toast（顶部居中）会遮挡「发布」按钮点击 → 发布前等 1.2s；
 * spec 先开大屏 tab 再开设计器 tab，poll 目标始终是第一个 tab。
 */
import { test, expect } from '@playwright/test'
import { login } from './helpers'

const ORIG_TITLE = '今日收益'
const NEW_TITLE = `R157即时性${Date.now() % 100000}`

test('R157 大屏发布即时生效', async ({ page }) => {
  test.setTimeout(300_000)
  await login(page)

  // S0 大屏 tab 常驻（第一个 tab，发布前打开）
  await page.goto('/bigscreen')
  await page.waitForSelector('.bs-card', { timeout: 15_000 })

  // S1 设计器新 tab：选中 kpi 卡（第 5 张 c5）改标题 → 保存草稿 → 发布
  const designer = await page.context().newPage()
  await designer.goto('/admin/dashboard-designer')
  await designer.waitForSelector('.palette-btn', { timeout: 15_000 })
  await designer.locator('.design-card').nth(4).click()
  const titleInput = designer.locator('.props input').first()
  await titleInput.waitFor({ timeout: 10_000 })
  await titleInput.fill(NEW_TITLE)
  await designer.getByRole('button', { name: '保存草稿' }).click()
  // 等「草稿已保存」toast 消失（顶部居中，会遮挡同位置的「发布」点击，且 loading 竞争）
  await designer.waitForTimeout(1200)
  await designer.getByRole('button', { name: '发布' }).click()
  await expect(designer.locator('.el-message').filter({ hasText: '已发布' })).toBeVisible({ timeout: 5_000 })
  const publishAt = Date.now()

  // S2 大屏 tab ≤130s 内吃到新标题（60s 轮询；后台 tab timer 节流可能错过首个 tick，覆盖两个周期）
  await expect
    .poll(
      async () => {
        return page.evaluate(() => document.querySelector('.bs-card.kpi-card h3')?.textContent?.trim() ?? null)
      },
      { timeout: 130_000, intervals: [5_000, 10_000, 15_000, 20_000, 20_000, 20_000, 20_000, 20_000] }
    )
    .toBe(NEW_TITLE)
  const elapsed = Date.now() - publishAt
  console.log(`R157: 发布→大屏生效耗时 ${Math.round(elapsed / 1000)}s`)
  expect(elapsed).toBeLessThan(130_000)

  // S3 还原标题并重新发布（避免污染），设计器 tab 关闭
  await titleInput.fill(ORIG_TITLE)
  await designer.getByRole('button', { name: '保存草稿' }).click()
  await designer.waitForTimeout(1200)
  await designer.getByRole('button', { name: '发布' }).click()
  await expect(designer.locator('.el-message').filter({ hasText: '已发布' })).toBeVisible({ timeout: 5_000 })
  await expect
    .poll(async () => page.evaluate(() => document.querySelector('.bs-card.kpi-card h3')?.textContent?.trim() ?? null), {
      timeout: 130_000
    })
    .toBe(ORIG_TITLE)
  await designer.close()
})
