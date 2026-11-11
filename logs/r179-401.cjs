// R179: 401 会话失效并发处理实测——坏 token 触发多请求同时 401，统计 toast 数量与跳转行为
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

async function run() {
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })

  const msgs = []
  page.on('console', (m) => { if (m.type() === 'error') msgs.push(m.text()) })
  const errs = []
  page.on('pageerror', (e) => errs.push(String(e)))

  // 先正常登录，把 ems_user 等本地状态准备好，再破坏 token
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  // 破坏 token：setToken 存的是原样字符串
  await page.evaluate(() => localStorage.setItem('ems_token', 'expired-token-r179'))

  // 进入一个多发请求的页面（首页看板：概览 + 图表 + 告警）
  await page.goto(BASE + '/dashboard')
  await page.waitForTimeout(2500)

  const snapshot = await page.evaluate(() => {
    const nodes = Array.from(document.querySelectorAll('.el-message'))
    return {
      count: nodes.length,
      texts: nodes.map((n) => (n.textContent || '').trim()),
      path: window.location.pathname,
      token: localStorage.getItem('ems_token'),
    }
  })

  const loginPage = await page.evaluate(() => {
    const nodes = Array.from(document.querySelectorAll('.el-message'))
    return { count: nodes.length, texts: nodes.map((n) => (n.textContent || '').trim()), path: window.location.pathname }
  })

  console.log('S1 失效后 2.5s 内 toast 数量:', snapshot.count)
  console.log('S1 toast 文案:', JSON.stringify(snapshot.texts))
  console.log('S1 当前路径:', snapshot.path, ' token:', snapshot.token)
  console.log('S2 跳登录后 toast:', JSON.stringify(loginPage))
  console.log('console.error 条数:', msgs.length)
  msgs.slice(0, 8).forEach((m, i) => console.log('  err' + (i + 1) + ':', m.slice(0, 160)))
  console.log('pageerror 条数:', errs.length)
  errs.slice(0, 5).forEach((m, i) => console.log('  pe' + (i + 1) + ':', m.slice(0, 160)))

  await page.screenshot({ path: 'logs/r179-401.png', fullPage: false })

  // 恢复：正常登录一次，保证后续轮次环境干净
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(2500)
  console.log('S3 恢复登录后路径:', await page.evaluate(() => window.location.pathname))

  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
