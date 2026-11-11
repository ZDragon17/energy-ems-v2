// R180b: 复核 /energy/analysis 与 /org/user-sites 的实际呈现（是否就地引导、是否误弹全局 toast）
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

async function shot(page, route, file) {
  const toasts = new Set()
  const timer = setInterval(async () => {
    const ts = await page.$$eval('.el-message', (els) => els.map((e) => e.textContent.trim())).catch(() => [])
    ts.forEach((t) => toasts.add(t))
  }, 60)
  await page.goto(BASE + route, { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2500)
  const info = await page.evaluate(() => ({
    alerts: [...document.querySelectorAll('.el-alert')].map((e) => ({
      type: e.className.match(/el-alert--(\w+)/)?.[1] || '',
      title: (e.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 90),
    })),
    empties: [...document.querySelectorAll('.el-empty__description')].map((e) => e.innerText.trim()),
  }))
  clearInterval(timer)
  await page.screenshot({ path: file, fullPage: true })
  console.log('==', route)
  console.log('   alerts:', info.alerts.length ? JSON.stringify(info.alerts, null, 0) : '(none)')
  console.log('   empties:', info.empties.length ? info.empties.join(' | ') : '(none)')
  console.log('   toasts:', toasts.size ? [...toasts].join(' | ') : '(none)')
}

async function run() {
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 950 } })
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  await shot(page, '/energy/analysis', 'logs/r180-energy-analysis.png')
  await shot(page, '/org/user-sites', 'logs/r180-user-sites.png')
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
