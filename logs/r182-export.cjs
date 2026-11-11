// R182: 报表中心导出 Excel 全链路（键盘交互选站点/模板）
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
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 950 }, acceptDownloads: true })
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push('PAGEERROR: ' + e.message))
  page.on('console', (m) => { if (m.type() === 'error') errors.push('CONSOLE: ' + m.text()) })

  // 登录
  await page.goto(BASE + '/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', 'admin123')
  await page.keyboard.press('Enter')
  await page.waitForURL('**/platform', { timeout: 20000 })

  await page.goto(BASE + '/reports', { waitUntil: 'domcontentloaded' })
  await page.waitForTimeout(1500)

  // S1: 选站点
  const siteSel = page.locator('.toolbar .el-select').first()
  await keyboardPick(page, siteSel)
  console.log('S1 站点:', (await siteSel.innerText().catch(() => 'n/a')).replace(/\s+/g, ' '))

  // S2: 选模板
  const templateSel = page.locator('.toolbar .el-select').nth(1)
  await keyboardPick(page, templateSel)
  console.log('S2 模板:', (await templateSel.innerText().catch(() => 'n/a')).replace(/\s+/g, ' '))

  // S3: 设日期范围（直接填输入框 + Enter）
  const dateInputs = page.locator('.el-date-editor input')
  await dateInputs.first().fill('2026-11-01')
  await page.waitForTimeout(300)
  await dateInputs.nth(1).fill('2026-11-08')
  await page.waitForTimeout(300)
  await page.keyboard.press('Enter')
  await page.waitForTimeout(500)
  console.log('S3 日期已设, 生成预览 disabled:', await page.locator('button:has-text("生成预览")').getAttribute('disabled'))

  // S4: 生成预览
  await page.locator('button:has-text("生成预览")').click()
  await page.waitForTimeout(4000)
  console.log('S4 预览表格行数:', await page.locator('.el-table__body tbody tr').count())
  console.log('S4 导出按钮 disabled:', await page.locator('button:has-text("导出 Excel")').getAttribute('disabled'))

  // S5: 导出
  const expBtn = page.locator('button:has-text("导出 Excel")')
  const disabled = await expBtn.getAttribute('disabled')
  if (disabled) {
    console.log('S5 导出按钮仍 disabled')
  } else {
    const [download] = await Promise.all([
      page.waitForEvent('download', { timeout: 15000 }).catch(() => null),
      expBtn.click(),
    ])
    if (download) {
      const fs = require('fs')
      const dir = path.join(process.cwd(), 'logs')
      const fpath = path.join(dir, download.suggestedFilename())
      console.log('S5 文件名:', download.suggestedFilename())
      const fh = await download.createReadStream()
      const chunks = []
      for await (const c of fh) chunks.push(c)
      fs.writeFileSync(fpath, Buffer.concat(chunks))
      console.log('S5 大小:', fs.statSync(fpath).size, 'bytes')
      console.log('S5 magic:', fs.readFileSync(fpath).slice(0, 4).toString('hex'))
    } else {
      console.log('S5 无下载事件')
    }
  }

  await page.screenshot({ path: 'logs/r182-preview.png' })
  console.log('S9 errors:', errors.length, errors.slice(0, 3))
  await browser.close()
}

run().catch((e) => { console.error('FAILED:', e.message); process.exit(1) })
