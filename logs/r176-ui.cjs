// R176 UI 实证：接通 listMonthlyBills 后「已生成月账单」只读表渲染与年份筛选。
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))
const fs = require('fs')
const BASE = 'http://localhost:5173'
const API = 'http://localhost:8081'
const pw = ((fs.readFileSync('.env', 'utf8').match(/E2E_ADMIN_PASSWORD=(.*)/) || [])[1] || 'admin123').trim()
const EXE = 'C:/Users/27374/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe'

async function main() {
  const browser = await chromium.launch({ executablePath: EXE, headless: true })
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const errors = []
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })
  page.on('pageerror', e => errors.push(String(e)))

  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', pw)
  await page.keyboard.press('Enter')
  await page.waitForTimeout(2500)

  // 进入收益报表
  await page.goto(BASE + '/revenue/report')
  await page.waitForTimeout(2000)

  // 切到「账单管理」tab（admin 可见）
  const billsTab = page.locator('.el-tabs__item', { hasText: '账单管理' })
  console.log('S1 账单管理 tab 存在:', await billsTab.count())
  await billsTab.click()
  await page.waitForTimeout(1800)

  // 断言「已生成月账单」标题与表格
  const title = page.locator('.gen-title', { hasText: '已生成月账单' })
  console.log('S2 已生成月账单区块:', await title.count())
  await title.scrollIntoViewIfNeeded()

  const monthlyTable = page.locator('.gen-card').filter({ has: title }).locator('.el-table')
  const rows = await monthlyTable.locator('.el-table__body-wrapper tr').count()
  console.log('S3 月账单表行数:', rows)
  const bodyText = await monthlyTable.innerText()
  console.log('S3 含 2026-10:', bodyText.includes('2026-10'))
  console.log('S3 明细片段:', bodyText.replace(/\s+/g, ' ').slice(0, 220))
  await page.screenshot({ path: 'logs/r176-monthly-bills.png', fullPage: true })

  // 年份筛选：切到去年应为空态（DB 只有 2026-10）
  const yearSelect = page.locator('.gen-card').filter({ has: title }).locator('.el-select').nth(1)
  await yearSelect.click()
  await page.waitForTimeout(400)
  const lastYear = String(new Date().getFullYear() - 1)
  const opt = page.locator('.el-select-dropdown__item', { hasText: lastYear + ' 年' }).last()
  console.log('S4 去年选项存在:', await opt.count())
  if (await opt.count()) {
    await opt.click()
    await page.waitForTimeout(1200)
    const emptyText = await monthlyTable.innerText()
    console.log('S4 切到 ' + lastYear + ' 后空态:', emptyText.includes('暂无已生成月账单'))
  }

  console.log('S5 console errors:', errors.length, errors.slice(0, 3))
  console.log(errors.length === 0 && await title.count() === 1 && bodyText.includes('2026-10') ? 'ALL PASS' : 'CHECK NEEDED')
  await browser.close()
}
main().catch(e => { console.log('ERR', e.message); process.exit(1) })
