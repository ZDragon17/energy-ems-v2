/** R60e 全站数据态走查：30 页遍历，检查 console error / 空态异常 / NaN */
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright')
const PAGES = [
  ['/dashboard', '首页'], ['/platform', '平台概览'], ['/platform/tenants', '客户管理'],
  ['/admin/users', '用户管理'], ['/admin/products', '产品物模型'], ['/admin/device-types', '设备类型'],
  ['/admin/manufacturers', '厂商品牌'], ['/admin/roles', '角色管理'], ['/admin/menus', '菜单管理'],
  ['/admin/licenses', '模块授权'], ['/admin/alert-templates', '告警模板'], ['/admin/tariff-templates', '电价模板'],
  ['/admin/operation-logs', '操作日志'], ['/alert/center', '告警中心'], ['/alert/rules', '告警规则'],
  ['/asset/sites', '站点管理'], ['/asset/devices', '设备列表'], ['/asset/wizard', '接入向导'],
  ['/asset/tariff', '电价方案'], ['/strategy/energy-storage', '储能策略'], ['/energy/analysis', '能耗分析'],
  ['/revenue/report', '收益报表'], ['/reports', '报表中心'], ['/carbon', '能碳报表'], ['/demand', '需量分析'],
  ['/oneline', '一次图设计'], ['/oneline-view', '一次图运行'], ['/workorders', '运维工单'],
  ['/evcs/dashboard', '光储充概览'], ['/evcs/chargers', '充电桩监控'], ['/evcs/storage', '储能管理'], ['/evcs/revenue', '光储充营收'],
  ['/compute/points', '虚拟电表'], ['/bigscreen/designer', '大屏设计器']
]
;(async () => {
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 1760, height: 980 } })
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push({ url: page.url(), text: m.text().slice(0, 110) }) })
  page.on('pageerror', (e) => errors.push({ url: page.url(), text: 'PAGEERROR ' + String(e).slice(0, 110) }))
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1200)
  await page.getByPlaceholder(/用户名|账号/).fill('admin')
  await page.getByPlaceholder(/密码/).fill('admin123')
  await page.getByRole('button', { name: /登\s*录/ }).click()
  await page.waitForTimeout(2500)
  let idx = 0
  for (const [path, name] of PAGES) {
    idx++
    await page.goto('http://localhost:5173' + path, { waitUntil: 'domcontentloaded' })
    await page.waitForTimeout(2200)
    const body = await page.locator('body').innerText()
    const nan = /NaN|Infinity/.test(body)
    if (nan) console.log(`[${idx}] ${name} (${path}): ⚠ NaN/Infinity 出现`)
  }
  console.log(`遍历 ${PAGES.length} 页完成`)
  console.log('console/page errors:', errors.length)
  const byUrl = {}
  for (const e of errors) { const k = e.url.replace('http://localhost:5173', ''); byUrl[k] = (byUrl[k] || 0) + 1 }
  for (const [u, n] of Object.entries(byUrl)) console.log(`  ${u} x${n}`)
  const sample = errors.slice(0, 6)
  for (const e of sample) console.log(`  样本: ${e.url.replace('http://localhost:5173', '')} → ${e.text}`)
  await browser.close()
})().catch((e) => { console.error('err:', e.message); process.exit(2) })
