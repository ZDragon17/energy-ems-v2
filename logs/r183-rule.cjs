// R183: 告警规则新建全流程（FormDrawer 表单 → 保存 → 列表验证 → 删除清理）
const path = require('path')
const { chromium } = require(path.resolve(process.cwd(), 'frontend/node_modules/playwright-core'))

const BASE = 'http://localhost:5173'
const EXE = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe'

async function keyboardPick(page, selectLocator) {
  await selectLocator.click()
  await page.waitForTimeout(400)
  await page.keyboard.press('ArrowDown')
  await page.waitForTimeout(200)
  await page.keyboard.press('Enter')
  await page.waitForTimeout(500)
}

async function run() {
  const browser = await chromium.launch({ executablePath: EXE })
  const page = await browser.newPage({ viewport: { width: 1440, height: 950 } })
  const errors = []
  page.on('pageerror', (e) => errors.push('PAGEERROR: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('CONSOLE: ' + m.text()) })

  // 登录
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  await page.goto(BASE + '/alert/rules', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1500)

  // S1: 点新建规则
  await page.locator('button:has-text("新建规则")').click()
  await page.waitForTimeout(800)
  console.log('S1 抽屉标题:', await page.locator('.el-drawer__title').innerText().catch(() => 'n/a'))

  // S2: 填表单
  const drawer = page.locator('.el-drawer').last()

  // 站点（第一个 el-select in drawer）
  const siteSel = drawer.locator('.el-select').first()
  await keyboardPick(page, siteSel)
  console.log('S2 站点:', (await siteSel.innerText().catch(() => 'n/a')).replace(/\s+/g, ' '))

  // 指标输入
  const metricInput = drawer.locator('input[placeholder*="soc"]')
  await metricInput.fill('soc')
  console.log('S2 指标 value:', await metricInput.inputValue())

  // 阈值输入（el-input-number nth(1)，nth(0) 是设备ID）
  const thresholdInput = drawer.locator('.el-input-number input').nth(1)
  await thresholdInput.fill('90')
  await thresholdInput.blur()
  await page.waitForTimeout(300)
  console.log('S2 阈值 value:', await thresholdInput.inputValue())

  // 级别（el-select nth(2)：nth(0)=站点 nth(1)=op nth(2)=级别）
  const levelSel = drawer.locator('.el-select').nth(2)
  await keyboardPick(page, levelSel)
  console.log('S2 级别:', (await levelSel.innerText().catch(() => 'n/a')).replace(/\s+/g, ' '))

  // S3: 保存（textarea 遮挡，用 evaluate 点击）
  await drawer.locator('.el-drawer__footer button.el-button--primary').evaluate((b) => b.click())
  await page.waitForTimeout(2500)
  const toasts = await page.locator('.el-message').allInnerTexts().catch(() => [])
  console.log('S3 toast:', toasts.slice(0, 3))

  // S4: 验证列表出现新规则（按站点名匹配，避免误匹配存量 site 200 的 soc 规则）
  await page.waitForTimeout(1000)
  const rows = await page.locator('.el-table__body tbody tr').count()
  console.log('S4 列表行数:', rows)
  const newRow = page.locator('.el-table__body tbody tr', { hasText: '全链路测试站' }).first()
  console.log('S4 新行存在:', await newRow.count())
  if (await newRow.count()) {
    const rowText = (await newRow.innerText().catch(() => '')).replace(/\s+/g, ' ')
    console.log('S4 新行内容:', rowText.slice(0, 150))
    await newRow.screenshot({ path: 'logs/r183-1-created.png' })
  }
  await page.screenshot({ path: 'logs/r183-2-list.png' })

  // S5: 清理 - 删除新建的规则
  if (await newRow.count()) {
    await newRow.locator('button:has-text("删除")').evaluate((b) => b.click())
    await page.waitForTimeout(600)
    // 确认框
    const confirmBtn = page.locator('.el-message-box__btns button', { hasText: '确定' }).first()
    if (await confirmBtn.count()) {
      await confirmBtn.evaluate((b) => b.click())
      await page.waitForTimeout(1500)
      const afterRows = await page.locator('.el-table__body tbody tr').count()
      const stillThere = await page.locator('.el-table__body tbody tr', { hasText: '全链路测试站' }).count()
      console.log('S5 删除后行数:', afterRows, '| 新建规则仍存在:', stillThere)
    }
  }

  console.log('S9 errors:', errors.length, errors.slice(0, 3))
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
