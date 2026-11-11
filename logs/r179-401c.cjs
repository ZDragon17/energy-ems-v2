// R179 v3: 已挂载页面上 token 失效后并发 401——客户端路由切换触发多请求
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

async function run() {
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })

  const api = []
  page.on('response', async (res) => {
    const u = res.url()
    if (!u.includes('/api/')) return
    let code = null
    try { const b = await res.json(); code = typeof b?.code === 'number' ? b.code : null } catch { }
    api.push({ url: u.replace(BASE, ''), status: res.status(), code })
  })
  const navs = []
  page.on('framenavigated', (f) => { if (f === page.mainFrame()) navs.push(f.url().replace(BASE, '')) })

  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })
  await page.goto(BASE + '/dashboard')
  await page.waitForTimeout(2000)

  // token 失效，但不刷新页面（只改本地存储），随后走客户端路由切到告警中心
  await page.evaluate(() => localStorage.setItem('ems_token', 'expired-token-r179'))
  api.length = 0
  navs.length = 0

  const link = page.locator('.el-menu-item, a', { hasText: '告警中心' }).first()
  const clicked = await link.count()
  if (clicked) await link.click()
  else await page.evaluate(() => { window.location.href = '/alert/center' })

  let peak = 0
  const series = []
  for (let i = 0; i < 50; i++) {
    const n = await page.evaluate(() => document.querySelectorAll('.el-message').length).catch(() => 0)
    if (n > peak) peak = n
    if (n > 0) series.push(n)
    await page.waitForTimeout(60)
  }

  const c401 = api.filter((a) => a.code === 401 || a.status === 401)
  console.log('菜单命中:', clicked)
  console.log('401 响应数:', c401.length)
  c401.forEach((a) => console.log('  ', a.url, 'http=' + a.status, 'code=' + a.code))
  console.log('全部 /api 响应:', api.length, JSON.stringify(api.map((a) => a.url + ':' + a.code)))
  console.log('toast 峰值:', peak, ' 序列:', JSON.stringify(series))
  console.log('跳转序列:', JSON.stringify(navs))
  console.log('最终路径:', await page.evaluate(() => window.location.pathname))

  await page.goto(BASE + '/login')
  await page.waitForTimeout(600)
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(2000)
  console.log('恢复后路径:', await page.evaluate(() => window.location.pathname))
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
