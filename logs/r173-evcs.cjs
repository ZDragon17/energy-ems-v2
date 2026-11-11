/**
 * R173 深挖：390px 下 /evcs/chargers 汇总条 .sum-item 右边缘超出视口 590px，
 * 但页面 scrollWidth=390（未撑破 body）。需确认是「内部滚动容器可横向滚到」
 * 还是「父容器 overflow:hidden 把内容裁掉看不见」。
 */
const path = require('path')
const pw = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = 'http://localhost:5173'

;(async () => {
  const browser = await pw.chromium.launch({ executablePath: CHROME, headless: true })
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 } })
  const page = await ctx.newPage()
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL((u) => !u.pathname.includes('/login'), { timeout: 15000 })
  await page.goto(BASE + '/evcs/chargers', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1600)

  const info = await page.evaluate(() => {
    const items = [...document.querySelectorAll('.sum-item')]
    const chain = (el) => {
      const out = []
      let p = el
      while (p && p !== document.body && out.length < 5) {
        const s = getComputedStyle(p)
        out.push({ cls: (typeof p.className === 'string' ? p.className : '').slice(0, 50), overflowX: s.overflowX, w: Math.round(p.getBoundingClientRect().width), scrollW: p.scrollWidth, clientW: p.clientWidth })
        p = p.parentElement
      }
      return out
    }
    return {
      count: items.length,
      items: items.map((el) => {
        const r = el.getBoundingClientRect()
        return { text: el.innerText.replace(/\s+/g, ' ').slice(0, 40), left: Math.round(r.left), right: Math.round(r.right), w: Math.round(r.width) }
      }),
      parentChain: items.length ? chain(items[items.length - 1]) : [],
      bodyScrollW: document.body.scrollWidth,
      docScrollW: document.documentElement.scrollWidth
    }
  })
  console.log('初始布局:', JSON.stringify(info, null, 2))
  await page.screenshot({ path: 'logs/r173-evcs-390.png', fullPage: false })

  // 实证：横滑后第 5 项是否进入视口（区分「可滚动查看」与「裁掉不可见」）
  const scrolled = await page.evaluate(() => {
    const bar = document.querySelector('.summary-bar')
    if (!bar) return null
    bar.scrollLeft = bar.scrollWidth
    const items = [...bar.querySelectorAll('.sum-item')]
    const last = items[items.length - 1]
    const r = last.getBoundingClientRect()
    return { scrollLeft: bar.scrollLeft, lastText: last.innerText.replace(/\s+/g, ' ').slice(0, 40), lastLeft: Math.round(r.left), lastRight: Math.round(r.right), inViewport: r.left >= 0 && r.right <= 390 }
  })
  console.log('横滑实证:', JSON.stringify(scrolled))
  await page.screenshot({ path: 'logs/r173-evcs-390-scrolled.png', fullPage: false })
  await browser.close()
  if (!scrolled || !scrolled.inViewport) {
    console.log('CONCLUSION: 横滑后末项仍不可见 → 内容裁切缺陷')
    process.exit(2)
  }
  console.log('CONCLUSION: 汇总条内部 overflow-x:auto 可横滑查看全部指标，非裁切缺陷；页面级无横向溢出')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
