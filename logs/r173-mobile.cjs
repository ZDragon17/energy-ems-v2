/**
 * R173 全站 390px 移动端横向溢出扫描（自主循环实证轮）。
 *
 * 判据：documentElement.scrollWidth / body.scrollWidth 是否 > viewport(390)+2，
 * 并找出超出视口最宽的元素（排除设计态固定宽画布：大屏/一次图设计器）。
 * 同时收集 console.error / pageerror。
 *
 * 已知基线：R158 验证过 390×844 告警中心批量恢复条与筛选器无溢出。
 * 本轮扩展到全站代表性路由，区分「宽画布设计态」与「布局 bug」。
 */
const path = require('path')
const pw = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'
const BASE = 'http://localhost:5173'
const VIEW_W = 390
const VIEW_H = 844

// 代表性路由：卡片/表格/图表/表单/列表/向导，含超管页与客户页
const ROUTES = [
  ['/dashboard', '首页概览'],
  ['/platform', '平台概览'],
  ['/platform/tenants', '客户管理'],
  ['/energy/analysis', '能耗分析'],
  ['/revenue/report', '收益报表'],
  ['/alert/center', '告警中心'],
  ['/alert/rules', '告警规则'],
  ['/workorders', '运维工单'],
  ['/asset/sites', '站点管理'],
  ['/asset/devices', '设备管理'],
  ['/admin/users', '用户管理'],
  ['/admin/roles', '角色管理'],
  ['/admin/operation-logs', '操作日志'],
  ['/admin/products', '产品物模型'],
  ['/reports', '报表中心'],
  ['/carbon', '能碳报表'],
  ['/demand', '需量分析'],
  ['/vpp/settlement', '收益结算'],
  ['/evcs/chargers', '充电桩监控'],
  ['/org/users', '用户管理(客户)'],
  ['/asset/wizard', '设备接入向导'],
  ['/admin/menus', '菜单管理'],
  ['/admin/tariff-templates', '电价方案模板']
]
// 设计态固定宽画布：390px 下横向溢出是预期（画布 1920 或固定 min-width）
const WIDE_CANVAS = new Set(['/bigscreen', '/oneline', '/oneline-view', '/admin/dashboard-designer'])

;(async () => {
  const browser = await pw.chromium.launch({ executablePath: CHROME, headless: true })
  const ctx = await browser.newContext({ viewport: { width: VIEW_W, height: VIEW_H } })
  const page = await ctx.newPage()
  const consoleErrors = []
  page.on('console', (m) => { if (m.type() === 'error') consoleErrors.push(m.text().slice(0, 160)) })
  page.on('pageerror', (e) => consoleErrors.push('PAGEERROR ' + String(e.message).slice(0, 160)))

  // 登录
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' })
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL((u) => !u.pathname.includes('/login'), { timeout: 15000 })
  console.log('登录完成 ->', new URL(page.url()).pathname)

  const overflow = []
  const ok = []
  const blocked = []
  for (const [route, label] of ROUTES) {
    consoleErrors.length = 0
    let navErr = ''
    try {
      await page.goto(BASE + route, { waitUntil: 'domcontentloaded', timeout: 15000 })
      await page.waitForTimeout(1400) // SSE/图表异步渲染，不用 networkidle
    } catch (e) { navErr = String(e.message).slice(0, 80) }

    const m = await page.evaluate((vw) => {
      const de = document.documentElement
      const body = document.body
      const sw = Math.max(de.scrollWidth || 0, body.scrollWidth || 0)
      // 找出右边缘超出视口最多的元素（忽略 SVG 内部、脚本、隐藏元素）
      let worst = null
      const all = body.querySelectorAll('*')
      for (const el of all) {
        const r = el.getBoundingClientRect()
        if (r.width === 0 || r.height === 0) continue
        const st = getComputedStyle(el)
        if (st.visibility === 'hidden' || st.display === 'none') continue
        const right = r.left + r.width
        if (right > vw + 2 && (!worst || right > worst.right)) {
          worst = { tag: el.tagName.toLowerCase(), cls: (el.className && typeof el.className === 'string' ? el.className : '').slice(0, 60), right: Math.round(right), w: Math.round(r.width) }
        }
      }
      return { sw, docW: de.clientWidth, worst, title: document.title }
    }, VIEW_W)

    const isWide = WIDE_CANVAS.has(route)
    const over = m.sw > VIEW_W + 2
    const tag = over ? 'OVER' : 'OK'
    if (over) overflow.push({ route, label, sw: m.sw, worst: m.worst, isWide })
    else ok.push(route)
    const bodyText = (await page.locator('body').innerText().catch(() => '')).slice(0, 60).replace(/\s+/g, ' ')
    if (/403|无权|未开通|无权限/.test(bodyText)) blocked.push(route)
    console.log(`[${tag}] ${route.padEnd(28)} sw=${String(m.sw).padEnd(5)} ${label}${m.worst ? ' worst=' + JSON.stringify(m.worst) : ''}${navErr ? ' navErr=' + navErr : ''}${consoleErrors.length ? ' consoleErr=' + consoleErrors.length : ''}`)
    if (over && !isWide) {
      await page.screenshot({ path: `logs/r173-${route.replace(/\W+/g, '_')}.png`, fullPage: false }).catch(() => {})
    }
  }
  await browser.close()

  console.log('\n=== 汇总 ===')
  console.log('OK 无溢出:', ok.length, ok.join(', '))
  console.log('OVERFLOW:', overflow.length)
  for (const o of overflow) console.log(`  ${o.route} sw=${o.sw} ${o.isWide ? '(设计态宽画布,预期)' : '(布局缺陷?)'} worst=${JSON.stringify(o.worst)}`)
  console.log('模块门控/403 页面:', blocked.length, blocked.join(', '))
  const realBugs = overflow.filter((o) => !o.isWide)
  console.log(realBugs.length === 0 ? 'CONCLUSION: 非设计态页面无横向溢出' : `CONCLUSION: ${realBugs.length} 个页面疑似布局缺陷`)
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
