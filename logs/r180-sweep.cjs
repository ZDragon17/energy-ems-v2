// R180: 43 条路由全量巡检——未捕获异常 / console 错误 / 接口非零码 / 空渲染
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

const ROUTES = [
  '/bigscreen', '/scene', '/admin/alert-templates', '/admin/dashboard-designer', '/admin/licenses',
  '/admin/menus', '/admin/operation-logs', '/admin/products', '/admin/roles', '/admin/tariff-templates',
  '/admin/users', '/alert/center', '/alert/rules', '/asset/devices', '/asset/sites', '/asset/tariff',
  '/asset/wizard', '/carbon', '/compute/points', '/dashboard', '/demand', '/devices/9601',
  '/energy/analysis', '/evcs/chargers', '/evcs/dashboard', '/evcs/revenue', '/evcs/storage', '/oneline',
  '/oneline-view', '/org/roles', '/org/user-sites', '/org/users', '/platform', '/platform/tenants',
  '/reports', '/revenue/report', '/strategy/energy-storage', '/vpp/dispatch', '/vpp/settlement',
  '/vpp/signing', '/workorders', '/login',
]

async function run() {
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })

  let buf = { pageerror: [], console: [], api: [] }
  page.on('pageerror', (e) => buf.pageerror.push(String(e).slice(0, 200)))
  page.on('console', (m) => { if (m.type() === 'error') buf.console.push(m.text().slice(0, 200)) })
  page.on('response', async (res) => {
    if (!res.url().includes('/api/')) return
    try {
      const b = await res.json()
      if (typeof b?.code === 'number' && b.code !== 0 && b.code !== 200) {
        buf.api.push(res.url().replace(BASE, '') + ' code=' + b.code + ' ' + String(b.message || '').slice(0, 60))
      }
    } catch { /* 非 JSON 响应（SSE/二进制）忽略 */ }
  })

  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  const report = []
  for (const r of ROUTES) {
    buf = { pageerror: [], console: [], api: [] }
    const t0 = Date.now()
    await page.goto(BASE + r, { waitUntil: 'domcontentloaded' })
    await page.waitForTimeout(1400)
    const state = await page.evaluate(() => ({
      p: window.location.pathname,
      text: (document.body.innerText || '').replace(/\s+/g, ' ').trim().length,
      tables: document.querySelectorAll('.el-table').length,
      empties: document.querySelectorAll('.el-empty').length,
    }))
    report.push({
      route: r,
      landed: state.p,
      textLen: state.text,
      tables: state.tables,
      empties: state.empties,
      ms: Date.now() - t0,
      pageerror: buf.pageerror,
      console: buf.console,
      api: buf.api,
    })
  }

  console.log('route | landed | textLen | tables | empties | ms | errors')
  for (const x of report) {
    const bad = x.pageerror.length + x.console.length + x.api.length
    console.log(
      x.route.padEnd(28),
      (x.landed || '').padEnd(24),
      String(x.textLen).padStart(5),
      String(x.tables).padStart(3),
      String(x.empties).padStart(3),
      String(x.ms).padStart(5),
      bad ? 'BAD' : 'ok'
    )
    x.pageerror.forEach((e) => console.log('    pageerror:', e))
    x.console.forEach((e) => console.log('    console  :', e))
    x.api.forEach((e) => console.log('    api      :', e))
  }
  const badCount = report.filter((x) => x.pageerror.length + x.console.length + x.api.length).length
  console.log('\n合计路由:', report.length, ' 有异常路由:', badCount)
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
