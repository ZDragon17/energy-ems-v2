/**
 * R174 验证：EVCS 汇总条窄屏换行修复。
 * T1 390px：5 个 sum-item 全部在视口内（right<=390）、summary-bar 无横向溢出、页面 scrollWidth=390
 * T2 1440px 桌面：单行不换行（对照，确认媒体查询不影响桌面）
 * T3 console/pageerror 0
 */
const path = require('path')
const pw = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = 'http://localhost:5173'

;(async () => {
  const browser = await pw.chromium.launch({ executablePath: CHROME, headless: true })
  const login = async (page) => {
    await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
    await page.fill('input[placeholder="账号"]', 'admin')
    await page.fill('input[placeholder="密码"]', 'admin123')
    await page.keyboard.press('Enter')
    await page.waitForURL((u) => !u.pathname.includes('/login'), { timeout: 15000 })
  }
  const errors = []

  // T1 390px
  const p1 = await browser.newPage({ viewport: { width: 390, height: 844 } })
  p1.on('console', (m) => { if (m.type() === 'error') errors.push('390 ' + m.text().slice(0, 120)) })
  p1.on('pageerror', (e) => errors.push('390 PAGEERROR ' + String(e.message).slice(0, 120)))
  await login(p1)
  await p1.goto(BASE + '/evcs/chargers', { waitUntil: 'domcontentloaded' })
  await p1.waitForTimeout(1600)
  const t1 = await p1.evaluate(() => {
    const bar = document.querySelector('.summary-bar')
    const items = [...bar.querySelectorAll('.sum-item')]
    return {
      count: items.length,
      items: items.map((el) => { const r = el.getBoundingClientRect(); return { text: el.innerText.replace(/\s+/g, ' ').slice(0, 30), right: Math.round(r.right), top: Math.round(r.top) } }),
      barOverflow: bar.scrollWidth - bar.clientWidth,
      barFlexWrap: getComputedStyle(bar).flexWrap,
      dividerDisplay: getComputedStyle(bar.querySelector('.sum-divider')).display,
      docScrollW: document.documentElement.scrollWidth,
      bodyScrollW: document.body.scrollWidth
    }
  })
  const allIn = t1.items.every((i) => i.right <= 392)
  console.log('T1 390px:', JSON.stringify(t1))
  console.log('T1 全部指标在视口内:', allIn, '| 汇总条无横溢:', t1.barOverflow <= 0, '| 页面无横溢:', t1.docScrollW <= 392, '| wrap:', t1.barFlexWrap, '| divider:', t1.dividerDisplay)
  await p1.screenshot({ path: 'logs/r174-evcs-390-fixed.png' })

  // T2 桌面 1440px
  const p2 = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  p2.on('pageerror', (e) => errors.push('1440 PAGEERROR ' + String(e.message).slice(0, 120)))
  await login(p2)
  await p2.goto(BASE + '/evcs/chargers', { waitUntil: 'domcontentloaded' })
  await p2.waitForTimeout(1600)
  const t2 = await p2.evaluate(() => {
    const bar = document.querySelector('.summary-bar')
    const items = [...bar.querySelectorAll('.sum-item')]
    return { flexWrap: getComputedStyle(bar).flexWrap, rows: new Set(items.map((el) => Math.round(el.getBoundingClientRect().top))).size, dividerDisplay: getComputedStyle(bar.querySelector('.sum-divider')).display, docScrollW: document.documentElement.scrollWidth }
  })
  console.log('T2 1440px:', JSON.stringify(t2), '| 单行:', t2.rows === 1, '| divider 可见:', t2.dividerDisplay !== 'none')
  await p2.screenshot({ path: 'logs/r174-evcs-1440.png' })

  console.log('T3 console/pageerror:', errors.length, errors.slice(0, 5).join(' | '))
  await browser.close()

  const pass = allIn && t1.barOverflow <= 0 && t1.docScrollW <= 392 && t1.barFlexWrap === 'wrap' && t2.rows === 1 && t2.dividerDisplay !== 'none' && errors.length === 0
  console.log(pass ? 'ALL PASS' : 'FAIL')
  if (!pass) process.exit(1)
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
