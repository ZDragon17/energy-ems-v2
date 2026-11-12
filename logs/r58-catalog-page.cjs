/** R58 实机：设备类型/厂商管理页渲染 + 产品表单联动下拉 + 向导品类卡字典化 */
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright')
;(async () => {
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 1760, height: 980 } })
  const errors = []
  page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text().slice(0, 120)) })
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1200)
  await page.getByPlaceholder(/用户名|账号/).fill('admin')
  await page.getByPlaceholder(/密码/).fill('admin123')
  await page.getByRole('button', { name: /登\s*录/ }).click()
  await page.waitForTimeout(2500)

  // S1 设备类型管理页
  await page.goto('http://localhost:5173/admin/device-types', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1800)
  let rows = await page.locator('tbody tr').count()
  let text = await page.locator('body').innerText()
  console.log('S1 设备类型页: rows=%d 含储能变流器=%s 含新建按钮=%s', rows, /储能变流器/.test(text), /新建类型/.test(text))
  await page.screenshot({ path: 'logs/r58-device-types.png' })

  // S2 厂商管理页
  await page.goto('http://localhost:5173/admin/manufacturers', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1800)
  rows = await page.locator('tbody tr').count()
  text = await page.locator('body').innerText()
  console.log('S2 厂商页: rows=%d 含Huawei=%s', rows, /Huawei/.test(text))
  await page.screenshot({ path: 'logs/r58-manufacturers.png' })

  // S3 产品页联动（新建抽屉下拉来自字典）
  await page.goto('http://localhost:5173/admin/products', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1800)
  text = await page.locator('body').innerText()
  console.log('S3a 产品页类型列展示名(储能变流器):', /储能变流器/.test(text))
  await page.getByRole('button', { name: /新建产品/ }).click()
  await page.waitForTimeout(1200)
  const drawer = page.locator('.el-drawer')
  await drawer.locator('.el-select').first().click()
  await page.waitForTimeout(800)
  const opts = await page.locator('.el-select-dropdown__item').allInnerTexts()
  console.log('S3b 产品表单类型下拉:', JSON.stringify(opts.slice(0, 6)))
  await page.screenshot({ path: 'logs/r58-product-form.png' })

  // S4 向导品类卡（字典化）
  await page.goto('http://localhost:5173/asset/wizard', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(2000)
  text = await page.locator('body').innerText()
  console.log('S4 向导品类卡(光伏逆变器):', /光伏逆变器/.test(text))
  await page.screenshot({ path: 'logs/r58-wizard.png' })

  console.log('console errors:', errors.length ? errors.slice(0, 3) : '(none)')
  await browser.close()
})().catch((e) => { console.error('probe error:', e.message); process.exit(2) })
