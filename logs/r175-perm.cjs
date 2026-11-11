/**
 * R175 权限双保险验证：
 * 1) 前端 canAssign（isAdmin||isSuperAdmin）隐藏派单入口；
 * 2) 后端 @SaCheckRole({SUPER_ADMIN,admin}, OR) 兜底，普通用户直接调 assign 返回 403。
 * 复用 R172 的建用户方式，finally 删除探针用户。
 */
const fs = require('fs')
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))
const ENV = {}
for (const line of fs.readFileSync('.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'
const BASE = 'http://localhost:5173'
const CHROME = 'C:/Users/27374/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe'

async function main() {
  const login = async (u, p) => {
    const r = await fetch(API + '/auth/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: u, password: p })
    })
    const d = await r.json()
    if (d.code !== 0) throw new Error('login fail ' + JSON.stringify(d))
    return d.data.token
  }
  const H = (t) => ({ Authorization: 'Bearer ' + t, 'Content-Type': 'application/json' })
  const adminTk = await login('admin', ENV.E2E_ADMIN_PASSWORD)

  const roles = await (await fetch(API + '/system/roles?pageNum=1&pageSize=500', { headers: H(adminTk) })).json()
    .then((r) => r.data?.records ?? [])
  const viewerRoleId = roles.find((r) => r.code !== 'SUPER_ADMIN' && r.code !== 'admin')?.id
  console.log('S0 viewerRoleId=', viewerRoleId)

  // 取一条工单用于 assign 调用（有则用它，无则新建一条测试工单）
  const ordersR = await (await fetch(API + '/work-orders', { headers: H(adminTk) })).json()
  const orders = Array.isArray(ordersR.data) ? ordersR.data : []
  let orderId = orders[0]?.id
  let createdId = null
  if (!orderId) {
    const sitesR = await (await fetch(API + '/sites?pageNum=1&pageSize=5', { headers: H(adminTk) })).json()
    const siteId = (sitesR.data?.records || sitesR.data || [])[0]?.id
    const c = await (await fetch(API + '/work-orders', {
      method: 'POST', headers: H(adminTk),
      body: JSON.stringify({ siteId, title: 'R175探针单' + Date.now(), priority: 'normal' })
    })).json()
    const again = await (await fetch(API + '/work-orders', { headers: H(adminTk) })).json()
    orderId = (Array.isArray(again.data) ? again.data : [])[0]?.id
    createdId = orderId
    console.log('S0 临时建工单 id=', orderId)
  }
  if (!orderId) throw new Error('无可用工单')

  const uname = 'r175' + (Date.now() % 100000)
  const pwd = 'R175pwd!23'
  const created = await (await fetch(API + '/system/users', {
    method: 'POST', headers: H(adminTk),
    body: JSON.stringify({ username: uname, nickname: 'R175探针', password: pwd, status: 1, roleIds: [viewerRoleId] })
  })).json()
  const list = await (await fetch(API + `/system/users?pageNum=1&pageSize=10&username=${uname}`, { headers: H(adminTk) })).json()
  const uid = list.data?.records?.[0]?.id
  console.log('S1 建普通用户:', created.code, 'id=', uid)

  let ok = false
  const browser = await chromium.launch({ executablePath: CHROME, headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  try {
    const userTk = await login(uname, pwd)
    // T1 后端兜底：普通用户直接调 assign → 403
    const r2 = await fetch(API + `/work-orders/${orderId}/assign`, {
      method: 'POST', headers: H(userTk), body: JSON.stringify({ assigneeId: 1 })
    })
    const d2 = await r2.json()
    console.log('S2 普通用户 assign -> code=', d2.code, 'msg=', d2.message || d2.msg || '')
    if (d2.code !== 403) throw new Error(`后端未拦截，code=${d2.code}`)

    // T2 前端隐藏：普通用户会话下 /workorders 页面中「派单」按钮不出现
    await page.goto(BASE + '/login')
    await page.fill('input[placeholder="账号"]', uname)
    await page.fill('input[placeholder="密码"]', pwd)
    await page.keyboard.press('Enter')
    await page.waitForTimeout(1500)
    await page.goto(BASE + '/workorders')
    await page.waitForTimeout(1500)
    const assignBtns = await page.locator('button:has-text("派单")').count()
    const bodyText = (await page.locator('body').innerText()).slice(0, 120).replace(/\s+/g, ' ')
    console.log('S3 普通用户页派单按钮数=', assignBtns, '| 页面片段:', bodyText)
    if (assignBtns !== 0) throw new Error('普通用户看到派单按钮')
    console.log('PASS: 前端隐藏 + 后端 403 兜底双保险生效')
    ok = true
  } finally {
    await browser.close()
    if (uid) {
      const del = await (await fetch(API + `/system/users/${uid}`, { method: 'DELETE', headers: H(adminTk) })).json()
      console.log('清理用户:', del.code === 0 ? '已删' : JSON.stringify(del).slice(0, 120))
    }
    if (createdId) {
      await fetch(API + `/work-orders/${createdId}/transition`, {
        method: 'POST', headers: H(adminTk), body: JSON.stringify({ action: 'close' })
      })
      console.log('清理工单: closed', createdId)
    }
  }
  if (!ok) process.exitCode = 1
}
main().catch((e) => { console.log('FAIL:', e.message); process.exitCode = 1 })
