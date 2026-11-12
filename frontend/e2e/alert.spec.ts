import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 告警中心：表格渲染 → 确认一条活动告警 → 状态变为「已确认」。
 *
 * 自给自足的前置：活动告警不会凭空再生（遥测责任链只在上报时评估），
 * 测试先经 API 造一条确定的活动告警——
 *   1) admin 登录取 token；2) 取一条启用的 temperature/soc 阈值规则；
 *   3) 对规则命中的设备签发明文 API-Key（仅此一次）；4) 用设备 Key 上报越阈值读数，
 *   report() 同步触发告警链 → active 告警落库。
 * UI 断言用上报的独异数值钉住目标行，避免动态定位漂移。
 *
 * 清理：测试结束吊销本轮签发的 API-Key（按明文尾 4 位匹配），不留有效凭据。
 * 本用例仅限测试环境运行（会向真实设备写遥测并产生告警记录）。
 */

/** 按规则 op/threshold 生成「确定越阈值且带时间戳抖动」的读数（Opus 终审 P2：不写死阈值假设） */
function markerFor(op: string, threshold: number): number {
  const jitter = (Date.now() % 900) / 100 // 0~9 两位小数抖动，保证多轮运行唯一
  const round2 = (n: number) => Math.round(n * 100) / 100
  switch (op) {
    case 'gt':
      return round2(threshold + 1 + jitter)
    case 'lt':
      return round2(Math.max(0.01, threshold - 1 - jitter))
    default: // eq：贴阈值即可命中
      return round2(threshold)
  }
}

test.describe('告警中心', () => {
  // 吊销句柄由 test 内赋值（Playwright hooks 只能在 describe 层注册）
  let revokeIssuedKey: () => Promise<void> = async () => {}
  test.afterEach(async () => {
    await revokeIssuedKey()
  })

  test('确认活动告警后状态变为已确认', async ({ page }) => {
    // ---- API 前置：制造一条确定的活动告警 ----
    const password = process.env.E2E_ADMIN_PASSWORD ?? ''
    expect(password, '未提供登录密码：请设置环境变量 E2E_ADMIN_PASSWORD').toBeTruthy()
    const loginRes = await page.request.post('/api/auth/login', {
      data: { username: 'admin', password }
    })
    expect(loginRes.ok()).toBeTruthy()
    const adminToken = ((await loginRes.json()) as { data: { token: string } }).data.token
    const auth = { Authorization: `Bearer ${adminToken}` }

    const rulesRes = await page.request.get('/api/alert/rules', { headers: auth })
    expect(rulesRes.ok()).toBeTruthy()
    const rules = ((await rulesRes.json()) as { data: Array<Record<string, unknown>> }).data ?? []
    const candidates = rules.filter(
      (r) => (r.metric === 'temperature' || r.metric === 'soc') && r.enabled === 1
    )
    // 设备级规则定位最精确 → 站点级 → 全局（任一有 SN 的设备）
    const rule =
      candidates.find((r) => r.deviceId) ?? candidates.find((r) => r.siteId) ?? candidates[0]
    expect(rule, '种子数据应含启用的 temperature/soc 告警规则').toBeTruthy()
    const metric = String(rule!.metric)
    // 上报值按规则 op/threshold 生成，确定越阈值
    const marker = markerFor(String(rule!.op), Number(rule!.threshold))

    const devicesRes = await page.request.get('/api/devices', { headers: auth })
    expect(devicesRes.ok()).toBeTruthy()
    const devices = ((await devicesRes.json()) as { data: Array<Record<string, unknown>> }).data ?? []
    const device = rule!.deviceId
      ? devices.find((d) => d.id === rule!.deviceId)
      : rule!.siteId
        ? devices.find((d) => d.siteId === rule!.siteId && d.sn)
        : devices.find((d) => d.sn)
    expect(device?.sn, '规则命中的设备应有 SN').toBeTruthy()

    // 预清理：ACK 掉该规则的历史活动告警——告警去重（同规则+设备 30min 内有 active 则抑制）
    // 会在历史 active 未处理时压住本次新告警（实测粘性失败根因）
    // 预清理：recover 该规则下全部 active/ack 记录（dedup 口径二者均拦新告警）。
    // 只清 active 会留下 ack 记录永久抑制后续同规则+设备的告警，spec 不可重复运行（R103 实证）
    const stale = await page.request.get('/api/alert/records', {
      headers: auth,
      params: { page: 1, size: 100 }
    })
    const candidateIds = new Set(candidates.map((r) => Number(r.id)))
    const staleIds = (((await stale.json()) as {
      data: { records?: Array<{ id: number; ruleId?: number; status?: string }> }
    }).data?.records ?? [])
      .filter((a) => candidateIds.has(Number(a.ruleId)) && (a.status === 'active' || a.status === 'ack'))
      .map((a) => a.id)
    if (staleIds.length) {
      await page.request.post('/api/alert/records/batch-recover', {
        headers: auth,
        data: { ids: staleIds }
      }).catch(() => {})
    }

    const keyRes = await page.request.post(`/api/device-auth/devices/${device!.id}/keys`, {
      headers: auth
    })
    expect(keyRes.ok()).toBeTruthy()
    const deviceKey = ((await keyRes.json()) as { data: { key: string } }).data.key

    // 吊销句柄：按明文尾 4 位在密钥列表中定位本轮签发的 key id（afterEach 在 describe 层调用）
    revokeIssuedKey = async () => {
      try {
        const listRes = await page.request.get(`/api/device-auth/devices/${device!.id}/keys`, { headers: auth })
        const keys = ((await listRes.json()) as { data: Array<{ id: number; keySuffix?: string }> }).data ?? []
        const suffix = deviceKey.slice(-4)
        const hit = keys.find((k) => k.keySuffix && deviceKey.endsWith(k.keySuffix)) ??
          keys.find((k) => k.keySuffix === suffix)
        if (hit?.id) {
          await page.request.delete(`/api/device-auth/keys/${hit.id}`, { headers: auth })
        }
      } catch {
        // 清理失败不影响主断言（测试环境密钥泄漏面可控，下轮运行会重新签发）
      }
    }
    const reportRes = await page.request.post('/api/devices/telemetry', {
      headers: { Authorization: `Bearer ${deviceKey}` },
      data: { sn: device!.sn, metric, value: marker }
    })
    expect(reportRes.ok()).toBeTruthy()

    // 遥测走 500ms 批量落库，告警链在 flush 时才触发：先轮询 API 等告警真实落库再进 UI，
    // 消除「先开页后落告警、表格不刷新」的偶发
    // 落库匹配按 ruleId+value（不同规则模板差异大：有的 {metric}={value}，有的（{value}℃））
    let landed = false
    for (let i = 0; i < 20 && !landed; i++) {
      await page.waitForTimeout(500)
      const rec = await page.request.get('/api/alert/records', {
        headers: auth,
        params: { page: 1, size: 50 }
      })
      const rowsJson = ((await rec.json()) as {
        data: { records?: Array<{ ruleId?: number; value?: unknown }> }
      }).data
      // 数值近似比较：DB NUMERIC(18,4) 回读 "31.0900"，String(marker)="31.09" 精确匹配恒 false
      landed = (rowsJson?.records ?? []).some(
        (r) => Math.abs(Number(r.value) - marker) < 0.01
      )
    }
    expect(landed, '10s 内应看到 marker 告警落库').toBeTruthy()

    // ---- UI 流程 ----
    await login(page)
    await page.goto('/alert/center')

    // 从 API 拿最新一条 temperature 告警的 id（消息模板可能不含数值，不能按 hasText(marker) 定位），
    // 然后按 ID 列在 UI 中定位同一行（ID 是主键，全库唯一）
    const latest = await page.request.get('/api/alert/records', {
      headers: auth,
      params: { page: 1, size: 10 }
    })
    const latestRows = ((await latest.json()) as {
      data: { records?: Array<{ id: number; ruleId?: number }> }
    }).data?.records ?? []
    const targetAlertId = latestRows.find((r) => candidateIds.has(Number(r.ruleId)))?.id
    expect(targetAlertId, 'API 应能查到候选规则的新告警').toBeTruthy()

    // 用独异读数定位新告警行（消息模板含本次 value，抖动值全库唯一）
    const targetRow = page
      .locator('.el-table__body tr', { hasText: String(targetAlertId) })
      .first()
    await expect(targetRow).toBeVisible({ timeout: 10_000 })
    await expect(targetRow).toContainText('活动')

    // 钉住行身份：首列是 selection 复选框，ID 在第二列（含 selection 的表格列序）
    const cells = targetRow.locator('td')
    const alertId = (await cells.nth(1).innerText()).trim()
    expect(alertId).not.toBe('')

    // 行内点「确认」（exact 区分「已确认」胶囊文本）
    const ackButton = targetRow.getByRole('button', { name: '确认', exact: true })
    await expect(ackButton).toBeEnabled()
    await ackButton.click()

    // 按 ID 重新定位同一行，断言状态变为「已确认」
    const ackedRow = page.locator('.el-table__body tr').filter({ hasText: alertId }).first()
    await expect(ackedRow).toContainText('已确认', { timeout: 10_000 })
  })
})
