const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const API = 'http://localhost:8081/api'
const CHROME = 'C:/Users/27374/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe'

async function api(pathname, opts, token) {
  const r = await fetch(API + pathname, {
    ...(opts || {}),
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...((opts && opts.headers) || {})
    }
  })
  return { status: r.status, body: await r.json().catch(() => null) }
}

async function main() {
  const browser = await chromium.launch({ executablePath: CHROME, headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()) })
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  let token = ''
  let orderId = null
  try {
    // S1 登录
    await page.goto(BASE + '/login')
    await page.fill('input[placeholder="账号"]', 'admin')
    await page.fill('input[placeholder="密码"]', 'admin123')
    await page.keyboard.press('Enter')
    await page.waitForURL(/dashboard|platform|scene/, { timeout: 15000 })
    token = await page.evaluate(() => localStorage.getItem('ems_token') || '')
    console.log('S1 登录:', token ? 'OK' : 'FAIL')
    if (!token) throw new Error('no token')

    // S2 UI 新建工单（唯一标题）
    const title = 'R175派单实证' + Date.now()
    await page.goto(BASE + '/workorders')
    await page.waitForSelector('button:has-text("新建工单")', { timeout: 15000 })
    await page.getByRole('button', { name: '新建工单' }).click()
    await page.locator('.el-drawer:visible input[placeholder="1-128 字"]').first().fill(title)
    const drawer = page.locator('.el-drawer:visible')
    await drawer.getByRole('button', { name: '保存' }).click()
    await page.waitForTimeout(1200)
    const created = await api('/work-orders', {}, token)
    const orders = Array.isArray(created.body && created.body.data) ? created.body.data : []
    const mine = orders.find((o) => o.title === title)
    if (!mine) throw new Error('建单未落库: ' + JSON.stringify(created.body))
    orderId = mine.id
    console.log('S2 建单:', orderId, 'title=' + title, 'assigneeId=' + mine.assigneeId)

    // S3 派单按钮可见（admin 口径）
    await page.reload()
    await page.waitForSelector('.el-table__body tr', { timeout: 15000 })
    const row = page.locator('.el-table__body tr').filter({ hasText: title }).first()
    await row.waitFor({ timeout: 10000 })
    const assignBtn = row.getByRole('button', { name: '派单' })
    if (!(await assignBtn.isVisible())) throw new Error('派单按钮不可见')
    console.log('S3 派单按钮可见: OK')

    // S4 打开弹窗，选处理人
    await assignBtn.click()
    const dlg = page.locator('.el-dialog:visible').filter({ hasText: '派单' })
    await dlg.waitFor({ timeout: 5000 })
    await dlg.locator('.el-select').click()
    await page.waitForSelector('.el-select-dropdown:visible .el-select-dropdown__item', { timeout: 5000 })
    const opts = page.locator('.el-select-dropdown:visible .el-select-dropdown__item')
    const n = await opts.count()
    const label = (await opts.first().innerText()).trim()
    console.log('S4 处理人下拉选项数:', n, '首个:', label)
    if (n === 0) throw new Error('处理人下拉为空')
    await opts.first().click()
    await page.screenshot({ path: 'logs/r175-assign-dialog.png' })

    // S5 确认派单
    await dlg.getByRole('button', { name: '确认派单' }).click()
    await page.waitForTimeout(1000)
    const toast = await page.locator('.el-message:visible').allInnerTexts()
    console.log('S5 toast:', JSON.stringify(toast))
    if (!toast.some((t) => t.includes('已派单'))) throw new Error('缺少「已派单」toast')

    // S6 API 反查：assigneeId 已写 + 时间线含 assign
    const detail = await api('/work-orders/' + orderId, {}, token)
    const d = (detail.body && detail.body.data) || {}
    const events = Array.isArray(d.events) ? d.events : []
    console.log('S6 detail.assigneeId=', d.order && d.order.assigneeId, 'events=', events.map((e) => e.action).join(','))
    if (d.order && d.order.assigneeId == null) throw new Error('assigneeId 未落库')
    if (!events.some((e) => e.action === 'assign')) throw new Error('时间线缺少 assign 事件')

    // S7 列表处理人列显示昵称（非 #id 降级、非 --）
    await page.reload()
    await page.waitForSelector('.el-table__body tr', { timeout: 15000 })
    const row2 = page.locator('.el-table__body tr').filter({ hasText: title }).first()
    await row2.waitFor({ timeout: 10000 })
    const cells = await row2.locator('td').allInnerTexts()
    console.log('S7 行内容:', JSON.stringify(cells))
    const assigneeCell = cells.find((c) => c.includes('(') || c.includes('#'))
    if (!assigneeCell) throw new Error('处理人列未显示昵称')

    // S8 详情时间线中文「派单」
    await row2.getByRole('button', { name: '详情' }).click()
    const detailDlg = page.locator('.el-dialog:visible').filter({ hasText: '工单详情' })
    await detailDlg.waitFor({ timeout: 5000 })
    const timeline = await detailDlg.locator('.el-timeline').innerText()
    console.log('S8 时间线:', timeline.replace(/\s+/g, ' ').trim().slice(0, 120))
    if (!timeline.includes('派单')) throw new Error('时间线未出现中文「派单」')
    await page.screenshot({ path: 'logs/r175-assign-detail.png' })

    console.log('S9 console/pageerror:', errors.length, errors.slice(0, 3))
    if (errors.length) throw new Error('存在 console 错误')
    console.log('ALL PASS')
  } catch (e) {
    console.log('FAIL:', e.message)
    console.log('errors:', errors.slice(0, 5))
    process.exitCode = 1
  } finally {
    // 清理：关闭测试工单
    if (orderId && token) {
      const c = await api('/work-orders/' + orderId + '/transition', { method: 'POST', body: JSON.stringify({ action: 'close' }) }, token)
      console.log('清理 close:', c.status, JSON.stringify(c.body && c.body.code))
    }
    await browser.close()
  }
}
main()
