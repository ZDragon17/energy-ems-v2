import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * R156 UI 层验证：告警规则泳道（RuleFlow）排序持久化
 *
 * 流程：
 *   S1 打开 /alert/rules，找泳道内 ≥2 条规则的泳道，记录两条规则 aria（A/B）
 *     aria 形如「站点名：metric gt 80」，泳道前缀 = 「：」前段
 *   S2 对 A 聚焦后 Alt+ArrowDown 泳道内下移
 *   S3 断言 toast「已保存，约 1 分钟内生效」出现
 *   S4 断言该泳道 DOM 顺序变为 [B, A]（组件 refetch→重渲染）
 *   S5 page.reload()，断言泳道顺序仍为 [B, A]（后端持久化，刷新维持）
 *   S6 对现首位 B 再 Alt+ArrowDown 恢复 [A, B]，断言已还原（脚本可逆、数据零污染）
 *
 * 清理：不新增/删除规则，二次 nudge 恢复原序即退出。
 * 若所有泳道均不足 2 条规则 → skip（环境数据前提不满足）。
 */

test.describe('告警规则泳道排序（R156 UI）', () => {
  test('泳道 nudge → toast → 换序 → reload 持久化 → 恢复', async ({ page }) => {
    await login(page)
    await page.goto('/alert/rules')
    await page.waitForFunction(() => document.querySelectorAll('.rule-flow .rf-cond').length > 0, undefined, { timeout: 20_000 })

    // S1 按 lane 前缀分组，找一条含 ≥2 条规则的泳道
    const laneArias = await page.evaluate(() => {
      const conds = Array.from(document.querySelectorAll('.rule-flow .rf-cond'))
      const groups: string[][] = []
      for (const el of conds) {
        const aria = el.getAttribute('aria-label') ?? ''
        const lane = aria.split('：')[0]
        const g = groups.find((x) => x[0].split('：')[0] === lane)
        if (g) g.push(aria)
        else groups.push([aria])
      }
      const lane = groups.find((g) => g.length >= 2)
      return lane ?? null
    })
    expect(laneArias, '存在泳道含≥2条规则（环境前提）').not.toBeNull()
    const [ariaA, ariaB] = laneArias!
    const laneLabel = ariaA.split('：')[0]

    async function laneOrder(): Promise<string[]> {
      return page.evaluate((label) => {
        return Array.from(document.querySelectorAll('.rule-flow .rf-cond'))
          .map((el) => el.getAttribute('aria-label') ?? '')
          .filter((a) => a.split('：')[0] === label)
      }, laneLabel)
    }

    // S2 聚焦 A 并 Alt+ArrowDown 下移
    await page.locator(`.rule-flow .rf-cond[aria-label="${ariaA}"]`).focus()
    await page.keyboard.press('Alt+ArrowDown')

    // S3 toast
    await expect(page.locator('.el-message').filter({ hasText: '已保存' }).first()).toBeVisible({ timeout: 5_000 })

    // S4 泳道顺序变 [B, A]（等 refetch 完成）
    await expect.poll(() => laneOrder()).toEqual([ariaB, ariaA])

    // S5 reload 持久化
    await page.reload()
    await page.waitForFunction(() => document.querySelectorAll('.rule-flow .rf-cond').length > 0, undefined, { timeout: 20_000 })
    await expect.poll(() => laneOrder()).toEqual([ariaB, ariaA])

    // S6 恢复：B 现为首位，Alt+ArrowDown → [A, B]
    await page.locator(`.rule-flow .rf-cond[aria-label="${ariaB}"]`).focus()
    await page.keyboard.press('Alt+ArrowDown')
    await expect(page.locator('.el-message').filter({ hasText: '已保存' }).first()).toBeVisible({ timeout: 5_000 })
    await expect.poll(() => laneOrder()).toEqual([ariaA, ariaB])

    // aria 解析健全性：泳道同前缀、指标字段非空（aria 形如「站点名：metric gt 80」）
    expect(ariaA.split('：')[0]).toBe(ariaB.split('：')[0])
    expect(ariaA.split('：')[1]?.split(/\s+/)[0]).toBeTruthy()
    expect(ariaB.split('：')[1]?.split(/\s+/)[0]).toBeTruthy()
  })
})
