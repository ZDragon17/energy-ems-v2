// R181: 用户-站点绑定全链路（UI 绑定 → 权限即时生效 → UI 解绑 → 权限即时收回）
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const API = 'http://localhost:8081/api'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const PASS = 'R181pass!23'
const uname = 'r181u' + Date.now().toString().slice(-6)

let adminToken = ''
let userId = null

async function api(method, url, body, token) {
  const res = await fetch(API + url, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  })
  return res.json()
}

async function login(username, password) {
  const j = await api('POST', '/auth/login', { username, password })
  return j.data?.token || null
}

/** el-select：点开 → 输入过滤（若有）→ 点匹配项 */
async function pick(page, selectLocator, text) {
  await selectLocator.click()
  const input = selectLocator.locator('input')
  if (await input.count()) await input.fill(text)
  const opt = page.locator('.el-select-dropdown:visible .el-select-dropdown__item', { hasText: text }).first()
  await opt.waitFor({ timeout: 8000 })
  await opt.click()
  await page.waitForTimeout(300)
}

async function run() {
  // ---------- 0. 造临时用户 ----------
  adminToken = await login('admin', 'admin123')
  if (!adminToken) throw new Error('admin 登录失败')
  const created = await api('POST', '/system/users', {
    username: uname, nickname: 'R181绑定测试', password: PASS, roleIds: [3],
  }, adminToken)
  if (created.code !== 0) throw new Error('建用户失败: ' + JSON.stringify(created))
  const users = await api('GET', '/system/users?pageNum=1&pageSize=500', null, adminToken)
  const tmp = (users.data.records || []).find((u) => u.username === uname)
  if (!tmp) throw new Error('新建用户查不到')
  userId = tmp.id
  console.log(`S0 临时用户 #${userId} ${uname}`)

  const uToken0 = await login(uname, PASS)
  const me0 = await api('GET', '/auth/me', null, uToken0)
  console.log('S0 绑定前 /auth/me visibleSiteIds =', JSON.stringify(me0.data?.visibleSiteIds))

  // ---------- 1. UI 绑定 ----------
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 950 } })
  const errors = []
  page.on('pageerror', (e) => errors.push(String(e).slice(0, 160)))
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text().slice(0, 160)) })

  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  page.on('request', (r) => { if (r.url().includes('/sites')) console.log('   >>', r.method(), r.url().replace(BASE, ''), r.postData() || '') });
  page.on('response', async (r) => {
    if (!r.url().includes('/sites')) return
    const b = await r.text().catch(() => '')
    console.log('   <<', r.status(), b.slice(0, 160))
  })

  await page.goto(BASE + '/org/user-sites', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1200)
  const before = await page.locator('.el-empty__description').first().innerText()
  console.log('S1 未选用户时空态:', JSON.stringify(before.trim()))

  await pick(page, page.locator('.us-toolbar .el-select').first(), 'R181绑定测试')
  await page.waitForTimeout(900)
  const emptyAfterPick = await page.locator('.el-table__empty-text, .el-empty__description').first().innerText().catch(() => '')
  console.log('S2 选中用户后表格空态:', JSON.stringify(emptyAfterPick.trim()))

  await pick(page, page.locator('.us-toolbar .el-select').nth(1), '全链路测试站')
  await page.locator('.us-toolbar button:has-text("添加")').click()
  await page.waitForTimeout(700)
  const confirmText = await page.locator('.el-message-box').innerText().catch(() => '')
  console.log('S3 绑定确认框:', JSON.stringify(confirmText.replace(/\s+/g,' ').slice(0,100)))
  await page.locator('.el-message-box__btns button:has-text("确认绑定")').click()
  await page.waitForTimeout(1200)
  const rows = await page.locator('.el-table__body tbody tr').count()
  const rowText = rows ? (await page.locator('.el-table__body tbody tr').first().innerText()).replace(/\s+/g, ' ') : ''
  console.log('S3 绑定后表格行数:', rows, '| 首行:', JSON.stringify(rowText))
  await page.screenshot({ path: 'logs/r181-1-bound.png', fullPage: true })

  const boundIds = await api('GET', `/users/${userId}/sites`, null, adminToken)
  console.log('S3 服务端绑定结果:', JSON.stringify(boundIds.data))

  // ---------- 2. 生效验证 ----------
  const uToken1 = await login(uname, PASS)
  const me1 = await api('GET', '/auth/me', null, uToken1)
  const devs1 = await api('GET', '/devices?siteId=205&pageNum=1&pageSize=10', null, uToken1)
  console.log('S4 绑定后 visibleSiteIds =', JSON.stringify(me1.data?.visibleSiteIds),
    '| /devices?siteId=205 code =', devs1.code, 'rows =', (devs1.data?.records || []).length)

  // ---------- 3. UI 解绑 ----------
  await page.locator('.el-table__body tbody tr').first().locator('button:has-text("移除")').click()
  await page.waitForTimeout(500)
  const boxText = await page.locator('.el-message-box').innerText().catch(() => '')
  console.log('S5 确认框:', JSON.stringify(boxText.replace(/\s+/g, ' ').slice(0, 80)))
  await page.locator('.el-message-box__btns button').last().click()
  await page.waitForTimeout(1500)
  const rowsAfter = await page.locator('.el-table__body tbody tr').count()
  const emptyAfter = await page.locator('.el-table__empty-text, .el-empty__description').first().innerText().catch(() => '')
  console.log('S6 解绑后行数:', rowsAfter, '| 空态:', JSON.stringify(emptyAfter.trim()))
  await page.screenshot({ path: 'logs/r181-2-unbound.png', fullPage: true })

  const unboundIds = await api('GET', `/users/${userId}/sites`, null, adminToken)
  console.log('S6 服务端绑定结果:', JSON.stringify(unboundIds.data))

  // ---------- 4. 收回验证 ----------
  const uToken2 = await login(uname, PASS)
  const me2 = await api('GET', '/auth/me', null, uToken2)
  const devs2 = await api('GET', '/devices?siteId=205&pageNum=1&pageSize=10', null, uToken2)
  console.log('S7 解绑后 visibleSiteIds =', JSON.stringify(me2.data?.visibleSiteIds),
    '| /devices?siteId=205 code =', devs2.code, 'msg =', devs2.message)

  console.log('S8 pageerror/console.error 数:', errors.length, errors.slice(0, 3))

  // ---------- 5. 清理 ----------
  const del = await api('DELETE', `/system/users/${userId}`, null, adminToken)
  const check = await api('GET', '/system/users?pageNum=1&pageSize=500', null, adminToken)
  const still = (check.data.records || []).some((u) => u.username === uname)
  console.log('S9 清理用户 code =', del.code, '| 仍存在 =', still)

  await browser.close()
}

run().catch(async (e) => {
  console.error('FAILED:', e.message)
  try { if (userId && adminToken) await api('DELETE', `/system/users/${userId}`, null, adminToken) } catch { /* 清理尽力而为 */ }
  process.exit(1)
})
