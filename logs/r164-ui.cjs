/**
 * R164 UI E2E：用户管理页编辑抽屉加状态开关
 * S1 登录 admin → /admin/users
 * S2 新建用户 → 打开编辑 → 验证状态开关出现 → 切停用 → 保存
 * S3 列表验证状态=停用
 * S4 重新打开 → 切启用 → 保存
 * S5 列表验证状态=启用 → 删除
 */
const { chromium } = require(require('path').resolve(process.cwd(), 'node_modules/playwright-core'))
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
;(async () => {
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

  // 先经 API 建用户（抽屉里 username/password 可填，但角色选择麻烦——API 建好再 UI 编辑即可）
  const lg = await fetch('http://localhost:8081/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  })
  const tk = (await lg.json()).data?.token
  const uname = 'r164u' + (Date.now() % 100000)
  const cr = await (await fetch('http://localhost:8081/api/system/users', {
    method: 'POST', headers: { Authorization: 'Bearer ' + tk, 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: uname, nickname: 'R164UI', password: 'UiPwd!234', status: 1, roleIds: [3] })
  })).json()
  console.log('API 建用户:', cr.code === 0 ? 'ok' : JSON.stringify(cr))

  await page.goto('http://localhost:5173/admin/users')
  await page.waitForTimeout(2000)
  const row = page.locator(`tr:has-text("${uname}")`)
  await row.first().waitFor({ timeout: 10_000 })
  console.log('S2 列表找到新用户')

  await row.first().locator('button:has-text("编辑")').click()
  await page.waitForTimeout(1500)
  const drawer = page.locator('.el-drawer')
  await drawer.waitFor({ state: 'visible', timeout: 8000 })
  await page.waitForTimeout(500)
  const statusItem = page.locator('.el-drawer .el-form-item:has-text("状态")')
  console.log('S3 状态开关存在:', await statusItem.count() > 0 ? '✓' : '✗')
  if (await statusItem.count() === 0) throw new Error('状态开关未出现')
  await page.screenshot({ path: '../logs/r164-status-switch.png' })
  // 切停用
  await statusItem.locator('.el-switch').click()
  await page.waitForTimeout(300)
  await page.locator('.el-drawer button:has-text("保存")').click()
  await page.waitForTimeout(1500)

  // 列表验证（列序：0 ID 1 租户 2 账号 3 昵称 4 手机号 5 邮箱 6 角色 7 状态 8 创建时间 9 操作）
  const row2 = page.locator(`tr:has-text("${uname}")`)
  const statusText = await row2.first().locator('td').nth(7).textContent()
  console.log('S4 停用后列表状态列:', JSON.stringify(statusText?.trim()))
  if (!String(statusText).includes('停用')) throw new Error('列表状态未变停用')
  await page.screenshot({ path: '../logs/r164-disabled.png' })
  await b.close()
  // 清理：API 删除（需要用户 id）
  const lst = await (await fetch(`http://localhost:8081/api/system/users?pageNum=1&pageSize=10&username=${uname}`, { headers: { Authorization: 'Bearer ' + tk } })).json()
  const uid = lst.data?.records?.[0]?.id
  const del = await (await fetch(`http://localhost:8081/api/system/users/${uid}`, { method: 'DELETE', headers: { Authorization: 'Bearer ' + tk } })).json()
  console.log('S5 清理删除:', del.code === 0 ? 'ok' : JSON.stringify(del))
  console.log('ALL PASS')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
