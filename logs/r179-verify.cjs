// R179 复验：会话失效提示 + 跳转锁 + 错误密码不误判 + 二次过期
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

/** 采样 N 次 toast，返回峰值与最后一次文案 */
async function sampleToasts(page, times = 50, gap = 60) {
  let peak = 0
  let last = []
  for (let i = 0; i < times; i++) {
    const info = await page
      .evaluate(() => ({
        n: document.querySelectorAll('.el-message').length,
        t: Array.from(document.querySelectorAll('.el-message')).map((x) => (x.textContent || '').trim()),
      }))
      .catch(() => ({ n: 0, t: [] }))
    if (info.n > peak) peak = info.n
    if (info.t.length) last = info.t
    await page.waitForTimeout(gap)
  }
  return { peak, last }
}

async function run() {
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errs = []
  page.on('pageerror', (e) => errs.push(String(e)))
  page.on('console', (m) => { if (m.type() === 'error') errs.push('console: ' + m.text()) })

  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })
  await page.goto(BASE + '/dashboard')
  await page.waitForTimeout(1500)

  // S1：页内 token 失效 → 401 → 应跳登录页且提示可见
  await page.evaluate(() => localStorage.setItem('ems_token', 'expired-token-r179-a'))
  await page.goto(BASE + '/alert/center')
  const s1 = await sampleToasts(page, 60)
  console.log('S1 路径:', await page.evaluate(() => window.location.pathname))
  console.log('S1 toast 峰值:', s1.peak, '文案:', JSON.stringify(s1.last))
  console.log('S1 标记残留:', await page.evaluate(() => sessionStorage.getItem('ems_session_expired')))
  console.log('S1 token:', await page.evaluate(() => localStorage.getItem('ems_token')))

  // S2：重新登录成功（新 token 应解除跳转锁）
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(2500)
  console.log('S2 路径:', await page.evaluate(() => window.location.pathname), 'token:', await page.evaluate(() => localStorage.getItem('ems_token')))

  // S3：再次过期——跳转锁必须已解除
  await page.goto(BASE + '/dashboard')
  await page.waitForTimeout(1200)
  await page.evaluate(() => localStorage.setItem('ems_token', 'expired-token-r179-b'))
  const codes = []
  const onResp = async (res) => {
    if (!res.url().includes('/api/')) return
    try {
      const b = await res.json()
      codes.push(res.url().replace(BASE, '') + ':' + (typeof b?.code === 'number' ? b.code : '?'))
    } catch {
      codes.push(res.url().replace(BASE, '') + ':non-json')
    }
  }
  page.on('response', onResp)
  await page.goto(BASE + '/alert/center')
  const s3 = await sampleToasts(page, 50)
  page.off('response', onResp)
  console.log('S3 二次过期 路径:', await page.evaluate(() => window.location.pathname), '峰值:', s3.peak, '文案:', JSON.stringify(s3.last))
  console.log('S3 /api 响应:', JSON.stringify(codes.slice(-8)))

  // S4：错误密码不应被当成「会话过期」
  await page.evaluate(() => { localStorage.clear(); sessionStorage.clear() })
  await page.goto(BASE + '/login')
  await page.waitForTimeout(800)
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'wrong-pass-r179')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(1500)
  const s4 = await page.evaluate(() => ({
    p: window.location.pathname,
    t: Array.from(document.querySelectorAll('.el-message')).map((x) => (x.textContent || '').trim()),
    flag: sessionStorage.getItem('ems_session_expired'),
  }))
  console.log('S4 错误密码:', JSON.stringify(s4))

  // 恢复
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForTimeout(2500)
  console.log('恢复后路径:', await page.evaluate(() => window.location.pathname))
  const unexpected = errs.filter((e) => !e.includes('用户名或密码错误'))
  console.log('pageerror/console.error 总数:', errs.length, ' 与错误密码无关:', unexpected.length, unexpected.slice(0, 4))
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
