/**
 * R163 验证：工单列表时间显示与墙钟一致（无时区偏移）。
 * 逻辑：API 创建工单 → UI 列表读 createTime 显示 → 与创建时刻对比（偏差 < 5 分钟即通过；
 * 若存在 UTC/本地混用会偏 8 小时）。
 */
const { chromium } = require(require('path').resolve(process.cwd(), 'node_modules/playwright-core'))
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'
;(async () => {
  const H = (t) => ({ Authorization: 'Bearer ' + t, 'Content-Type': 'application/json' })
  const lg = await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  })
  const tk = (await lg.json()).data?.token

  // 创建工单
  const title = `R163时区验证${Date.now() % 100000}`
  const created = await (await fetch(API + '/work-orders', {
    method: 'POST', headers: H(tk),
    body: JSON.stringify({ siteId: 205, title, priority: 'normal', description: 'R163 时区一致性验证临时工单' })
  })).json()
  console.log('创建响应:', JSON.stringify(created).slice(0, 300))
  const woId = created.data?.id || created.data
  if (!woId) throw new Error('工单创建失败: ' + JSON.stringify(created))
  console.log('创建工单 #', woId, title)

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
  await page.goto('http://localhost:5173/workorders')
  await page.waitForTimeout(2500)

  // 找到该工单行的 createTime 列
  const row = page.locator(`tr:has-text("${title}")`)
  await row.first().waitFor({ timeout: 10_000 })
  const cells = await row.first().locator('td').allTextContents()
  const timeCell = cells.find((c) => /\d{2}-\d{2} \d{2}:\d{2}/.test(c)) || ''
  console.log('列表时间显示:', JSON.stringify(timeCell))

  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  const expected = `${pad(now.getMonth() + 1)}-${pad(now.getDate())} ${pad(now.getHours())}:${pad(now.getMinutes())}`
  const [mm, dd, hh, minStr] = timeCell.trim().match(/(\d{2})-(\d{2}) (\d{2}):(\d{2})/)?.slice(1) || []
  const h = parseInt(hh)
  const min = parseInt(minStr)
  const expectedMins = now.getHours() * 60 + now.getMinutes()
  const actualMins = h * 60 + min
  const diff = Math.abs(actualMins - expectedMins)
  const dateMatch = mm === pad(now.getMonth() + 1) && dd === pad(now.getDate())
  console.log(`期望约 ${expected}，实际 ${timeCell.trim()}，日期匹配=${dateMatch}，分钟差=${diff}`)
  if (!dateMatch || diff > 5) throw new Error(`时间偏移超限！可能存在时区问题（diff=${diff}min）`)

  await page.screenshot({ path: '../logs/r163-list.png' })
  await b.close()

  // 清理：关闭工单后删除？工单无删除 API —— 查 status。直接留痕也行，但保持整洁：
  // 把它 close 掉（transition close）
  const cl = await (await fetch(API + `/work-orders/${woId}/transition`, {
    method: 'POST', headers: H(tk),
    body: JSON.stringify({ action: 'close', note: 'R163 验证完成' })
  })).json()
  console.log('清理 close:', cl.code === 0 ? 'ok' : JSON.stringify(cl))
  console.log('ALL PASS')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
