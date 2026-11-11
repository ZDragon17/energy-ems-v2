// R179 v2: 401 并发实测——统计 401 响应数 + toast 峰值 + 跳转方式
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
    try {
      const body = await res.json()
      code = typeof body?.code === 'number' ? body.code : null
    } catch { code = null }
    api.push({ url: u.replace(BASE, ''), status: res.status(), code })
  })
  const navs = []
  page.on('framenavigated', (f) => { if (f === page.mainFrame()) navs.push(f.url().replace(BASE, '')) })

  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  await page.evaluate(() => localStorage.setItem('ems_token', 'expired-token-r179'))
  api.length = 0
  navs.length = 0

  await page.goto(BASE + '/dashboard')

  // 每 60ms 采样一次 toast，记录峰值
  let peak = 0
  const peaks = []
  for (let i = 0; i < 60; i++) {
    const n = await page.evaluate(() => document.querySelectorAll('.el-message').length).catch(() => 0)
    if (n > peak) peak = n
    if (n > 0) peaks.push(n)
    await page.waitForTimeout(60)
  }

  const end = await page.evaluate(() => ({
    path: window.location.pathname,
    toast: Array.from(document.querySelectorAll('.el-message')).map((n) => (n.textContent || '').trim()),
  }))

  const c401 = api.filter((a) => a.code === 401 || a.status === 401)
  console.log('401 响应数:', c401.length)
  c401.forEach((a) => console.log('  ', a.url, 'http=' + a.status, 'code=' + a.code))
  console.log('全部 /api 响应数:', api.length)
  console.log('toast 峰值:', peak, ' 采样序列:', JSON.stringify(peaks.slice(0, 12)))
  console.log('跳转序列:', JSON.stringify(navs))
  console.log('最终:', JSON.stringify(end))

  // 恢复
  await page.goto(BASE + '/login')
  await page.waitForTimeout(800)
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(2500)
  console.log('恢复后路径:', await page.evaluate(() => window.location.pathname))
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
