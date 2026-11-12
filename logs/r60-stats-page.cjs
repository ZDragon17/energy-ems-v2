/** R60d 统计页数据呈现验收：首页概览/收益报表/能耗分析/告警中心/充电桩/收益构成 */
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright')
;(async () => {
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 1760, height: 980 } })
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text().slice(0, 100)) })
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1200)
  await page.getByPlaceholder(/用户名|账号/).fill('admin')
  await page.getByPlaceholder(/密码/).fill('admin123')
  await page.getByRole('button', { name: /登\s*录/ }).click()
  await page.waitForTimeout(2800)

  // S1 首页概览
  await page.goto('http://localhost:5173/dashboard', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3000)
  let t = await page.locator('body').innerText()
  const kpi = t.match(/今日收益[^\d]*([\d,.]+)/)
  console.log('S1 首页: 今日收益=%s 功率曲线图=%s 峰平谷=%s', kpi ? kpi[1] : '0/无', /近 24 小时功率曲线|功率曲线/.test(t), /峰平谷电量构成/.test(t))
  await page.screenshot({ path: 'logs/r60-dashboard.png' })

  // S2 收益报表
  await page.goto('http://localhost:5173/revenue/report', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3000)
  t = await page.locator('body').innerText()
  console.log('S2 收益页: 含收益数字=%s 含饼图构成=%s', /\d{3,}/.test(t.replace(/[,.]/g, '')), /收益构成|套利/.test(t))
  await page.screenshot({ path: 'logs/r60-revenue.png' })

  // S3 能耗分析
  await page.goto('http://localhost:5173/energy/analysis', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(3000)
  t = await page.locator('body').innerText()
  console.log('S3 能耗页: 有数据曲线/数字=%s', /\d{3,}/.test(t.replace(/[,.]/g, '')))
  await page.screenshot({ path: 'logs/r60-energy.png' })

  // S4 告警中心
  await page.goto('http://localhost:5173/alert/center', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2500)
  t = await page.locator('body').innerText()
  console.log('S4 告警页: 有告警行=%s', /紧急|警告|提示|活动/.test(t))
  await page.screenshot({ path: 'logs/r60-alerts.png' })

  // S5 充电桩监控
  await page.goto('http://localhost:5173/evcs/chargers', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2500)
  t = await page.locator('body').innerText()
  console.log('S5 充电桩页: 有功率/电量数据=%s', /kW|kWh|充电/.test(t))
  await page.screenshot({ path: 'logs/r60-chargers.png' })

  // S6 收益构成
  await page.goto('http://localhost:5173/revenue/report', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2000)
  t = await page.locator('body').innerText()
  console.log('S6 收益构成明细: 有账期明细=%s', /明细|今日|¥/.test(t))

  console.log('console errors:', errors.length ? errors.slice(0, 4) : '(none)')
  await browser.close()
})().catch((e) => { console.error('probe error:', e.message); process.exit(2) })
