import { test, expect } from '@playwright/test'
import { login } from './helpers'

/**
 * 告警中心：表格渲染 → 确认一条活动告警 → 状态变为「已确认」。
 *
 * 自给自足且可并行（R107 走查修订）：
 *   此前用例复用站点上的真实规则与设备，page-health 等并发用例访问页面时
 *   模拟器遥测会命中同一规则并生成 active 记录——告警去重（同规则+设备 30min 内
 *   有 active 则抑制）把本用例的 marker 告警吞掉，表现为偶发失败。
 *   现改为「专属设备 + 专属设备级规则」：并发流量不会命中测试自己的规则，
 *   既消除干扰，也不再依赖站点既有规则。
 *
 * 流程：建一次性设备 → 建设备级规则 → 签发设备 API-Key → 上报越阈值读数 →
 *      轮询等告警落库 → UI 按告警 id 定位该行 → 点「确认」→ 断言状态。
 * 清理：删除规则、吊销本轮签发的 Key、删除一次性设备（finally 兜底）。
 */
test.describe('告警中心', () => {
  test('确认活动告警后状态变为已确认', async ({ page }) => {
    const password = process.env.E2E_ADMIN_PASSWORD ?? ''
    expect(password, '未提供登录密码：请设置环境变量 E2E_ADMIN_PASSWORD').toBeTruthy()

    // ---- API 前置：登录 ----
    const loginRes = await page.request.post('/api/auth/login', {
      data: { username: 'admin', password }
    })
    expect(loginRes.ok()).toBeTruthy()
    const adminToken = ((await loginRes.json()) as { data: { token: string } }).data.token
    const auth = { Authorization: `Bearer ${adminToken}` }

    // ---- 建一次性设备（取当前库的可见站点与产品模板） ----
    const stamp = Date.now()
    const sn = `E2E-ALERT-${stamp}`
    const sitesRes = await page.request.get('/api/sites', { headers: auth })
    expect(sitesRes.ok(), '站点列表应可访问').toBeTruthy()
    const sites = ((await sitesRes.json()) as { data: { records: Array<{ id: number }> } }).data.records
    expect(sites.length, '应存在可见站点').toBeGreaterThan(0)
    const siteId = sites[0].id
    const productsRes = await page.request.get('/api/devices/products', { headers: auth })
    const products = ((await productsRes.json()) as { data: Array<{ id: number; category: string }> }).data
    const product = products.find((entry) => entry.category === 'pcs')
    if (!product) throw new Error('应存在储能变流器产品模板')

    const devRes = await page.request.post('/api/devices', {
      headers: auth,
      data: { siteId, productId: product.id, sn, name: `E2E 告警设备 ${stamp}`, protocol: 'mqtt' }
    })
    expect(devRes.ok(), '创建一次性设备失败').toBeTruthy()
    const deviceId = ((await devRes.json()) as { data: { id: number } }).data.id

    // ---- 建专属设备级规则 ----
    // metric 用本次运行唯一的名字：后端规则缓存以 metric 为键、TTL 60 秒
    // （ThresholdNode.ruleCache），新建规则在缓存过期前不参与匹配——沿用既有
    // temperature 指标会让本用例在缓存未失效时恒不命中；唯一指标名无缓存，
    // 匹配即时生效，且并发用例的流量不会命中本规则（设备级 scope + 独立指标）。
    const threshold = 40 + Math.floor(Math.random() * 5)
    const marker = threshold + 1.5
    const metric = `e2e_probe_${stamp}`
    const ruleRes = await page.request.post('/api/alert/rules', {
      headers: auth,
      data: {
        siteId,
        deviceId,
        metric,
        op: 'gt',
        threshold,
        level: 'urgent',
        messageTpl: 'E2E 专用规则：{metric}={value}',
        enabled: 1
      }
    })
    expect(ruleRes.ok(), '创建专属告警规则失败').toBeTruthy()
    const ruleId = ((await ruleRes.json()) as { data: { id: number } }).data.id

    // ---- 签发设备 API-Key（明文只此一次可见） ----
    const keyRes = await page.request.post(`/api/device-auth/devices/${deviceId}/keys`, { headers: auth })
    expect(keyRes.ok(), '签发设备 API-Key 失败').toBeTruthy()
    const deviceKey = ((await keyRes.json()) as { data: { key: string } }).data.key

    // ---- 清理（finally 兜底：断言失败也不留规则/密钥/设备） ----
    const cleanup = async () => {
      await page.request.delete(`/api/alert/rules/${ruleId}`, { headers: auth }).catch(() => {})
      const keysRes = await page.request
        .get(`/api/device-auth/devices/${deviceId}/keys`, { headers: auth })
        .catch(() => null)
      const rows = ((await keysRes?.json()) as { data: Array<{ id: number; keySuffix?: string }> } | undefined)
        ?.data ?? []
      for (const k of rows) {
        if (k.keySuffix && deviceKey.endsWith(k.keySuffix)) {
          await page.request.delete(`/api/device-auth/keys/${k.id}`, { headers: auth }).catch(() => {})
        }
      }
      await page.request.delete(`/api/devices/${deviceId}`, { headers: auth }).catch(() => {})
    }

    try {
      // ---- 上报越阈值读数 → 告警链产生 active 告警 ----
      const reportRes = await page.request.post('/api/devices/telemetry', {
        headers: { Authorization: `Bearer ${deviceKey}` },
        data: { sn, metric, value: marker }
      })
      expect(reportRes.ok(), '设备遥测上报失败').toBeTruthy()

      // 遥测走 500ms 批量落库，告警链在 flush 时才触发：轮询等告警真实落库
      let landed = false
      for (let i = 0; i < 20 && !landed; i++) {
        await page.waitForTimeout(500)
        const rec = await page.request.get('/api/alert/records', {
          headers: auth,
          params: { page: 1, size: 50 }
        })
        const rowsJson = (await rec.json()) as {
          data: { records?: Array<{ ruleId?: number; value?: unknown }> }
        }
        landed = (rowsJson.data?.records ?? []).some(
          (r) => Number(r.ruleId) === ruleId && Math.abs(Number(r.value) - marker) < 0.01
        )
      }
      expect(landed, '10s 内应看到专属规则告警落库').toBeTruthy()

      // ---- UI 流程 ----
      await login(page)
      await page.goto('/alert/center')

      // 按专属规则 id 定位目标行（规则 id 全库唯一，避免与并发用例的行混淆）
      const latest = await page.request.get('/api/alert/records', {
        headers: auth,
        params: { page: 1, size: 20 }
      })
      const latestRows = ((await latest.json()) as {
        data: { records?: Array<{ id: number; ruleId?: number }> }
      }).data?.records ?? []
      const targetAlertId = latestRows.find((r) => Number(r.ruleId) === ruleId)?.id
      expect(targetAlertId, 'API 应能查到专属规则的新告警').toBeTruthy()

      const targetRow = page.locator('.el-table__body tr', { hasText: String(targetAlertId) }).first()
      await expect(targetRow).toBeVisible({ timeout: 10_000 })
      await expect(targetRow).toContainText('活动')

      // 行内点「确认」（exact 区分「已确认」胶囊文本）
      const ackButton = targetRow.getByRole('button', { name: '确认', exact: true })
      await expect(ackButton).toBeEnabled()
      await ackButton.click()

      // 按 ID 重新定位同一行，断言状态变为「已确认」
      const ackedRow = page.locator('.el-table__body tr').filter({ hasText: String(targetAlertId) }).first()
      await expect(ackedRow).toContainText('已确认', { timeout: 10_000 })
    } finally {
      await cleanup()
    }
  })
})
