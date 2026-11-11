/**
 * R165 复验：启用路径按钮标签 + API 状态确认（消除 toast 时序歧义）
 */
const { chromium } = require(require('path').resolve(process.cwd(), 'node_modules/playwright-core'))
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'
const H = (tk) => ({ Authorization: 'Bearer ' + tk, 'Content-Type': 'application/json' })

;(async () => {
  // API 层：确认当前状态
  const lg = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: H(undefined),
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  })).json()
  const tk = lg.data.token
  const lst = await (await fetch(API + '/tenants', { headers: H(tk) })).json()
  const t = Array.isArray(lst) ? lst : lst.data
  const target = t.find((x) => x.name === 'r165ui91957')
  console.log('API 层：目标租户 status =', target?.status, '(期望 0 停用态)')

  // UI 层：点启用 → 确认 → 按钮应变「停用」
  const b = await chromium.launch({
    executablePath: 'C:/Users/27374/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe',
    headless: true
  })
  const page = await b.newPage({ viewport: { width: 1440, height: 900 } })
  await page.goto('http://localhost:5173/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', ENV.E2E_ADMIN_PASSWORD)
  await page.click('button:has-text("登 录")')
  await page.waitForURL((u) => !String(u).includes('/login'), { timeout: 10_000 })
  await page.goto('http://localhost:5173/platform/tenants')
  await page.waitForTimeout(2500)
  const row = page.locator('tr:has-text("r165ui91957")')
  await row.first().waitFor({ timeout: 10_000 })

  // 清掉可能残留的 toast
  await page.evaluate(() => document.querySelectorAll('.el-message').forEach((n) => n.remove()))
  const btn = row.first().locator('button:has-text("启用")')
  console.log('UI 层：启用按钮存在:', await btn.count() > 0)
  await btn.click()
  await page.waitForTimeout(500)
  await page.locator('.el-message-box button:has-text("确定")').click()
  await page.waitForTimeout(1500)
  const btnAfter = row.first().locator('button:has-text("停用")')
  console.log('UI 层：启用后按钮变「停用」:', await btnAfter.count() > 0 ? '✓' : '✗')
  await page.screenshot({ path: '../logs/r165-4-reenabled.png' })

  // API 复核
  const lst2 = await (await fetch(API + '/tenants', { headers: H(tk) })).json()
  const t2 = Array.isArray(lst2) ? lst2 : lst2.data
  const target2 = t2.find((x) => x.name === 'r165ui91957')
  console.log('API 复核：status =', target2?.status, '(期望 1 启用态)')

  // 清理：停用
  await fetch(API + '/tenants/' + target2.id, { method: 'PUT', headers: H(tk), body: JSON.stringify({ status: 0 }) })
  console.log('清理：已停用 id=' + target2.id)
  await b.close()
  console.log('DONE')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
