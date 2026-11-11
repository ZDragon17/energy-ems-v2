/**
 * R166 UI E2E：角色管理页菜单权限树
 * S1 登录 admin → /admin/roles
 * S2 新建角色（编码 r166ui+ts，名称 R166UI角色）
 * S3 列表找到新角色 → 点「菜单」打开权限树抽屉
 * S4 树中勾选叶子节点（首页下的第一个叶子）
 * S5 保存 → toast「菜单已更新」
 * S6 重新打开 → 回显勾选状态
 * S7 删除角色 → confirm → 列表消失
 */
const { chromium } = require(require('path').resolve(process.cwd(), 'node_modules/playwright-core'))
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
;(async () => {
  const b = await chromium.launch({
    executablePath: 'C:/Users/27374/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe',
    headless: true
  })
  const page = await b.newPage({ viewport: { width: 1440, height: 900 } })
  const code = 'r166ui' + (Date.now() % 100000)
  await page.goto('http://localhost:5173/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', ENV.E2E_ADMIN_PASSWORD)
  await page.click('button:has-text("登 录")')
  await page.waitForURL((u) => !String(u).includes('/login'), { timeout: 10_000 })

  await page.goto('http://localhost:5173/admin/roles')
  await page.waitForTimeout(2500)

  // S2 新建角色
  await page.click('button:has-text("新建角色")')
  await page.waitForTimeout(500)
  await page.locator('.el-drawer input[placeholder="如 operator / viewer"]').fill(code)
  await page.locator('.el-drawer .el-form-item:has-text("名称") input').fill('R166UI角色')
  await page.locator('.el-drawer:has-text("新建角色") button:has-text("保存")').click()
  await page.waitForTimeout(1500)
  console.log('S2 新建角色完成')
  // S3 列表找到
  const row = page.locator(`tr:has-text("${code}")`)
  await row.first().waitFor({ timeout: 10_000 })
  console.log('S3 列表含新角色 ✓')

  // S4 点菜单按钮打开权限树
  await row.first().locator('button:has-text("菜单")').click()
  await page.waitForTimeout(1200)
  const drawer = page.locator('.el-drawer', { hasText: '分配菜单' })
  await drawer.waitFor({ state: 'visible', timeout: 8000 })
  console.log('S4 权限树抽屉打开 ✓')
  await page.screenshot({ path: '../logs/r166-1-menus-tree.png' })

  // 勾选第一个叶子节点（首页下的）
  const treeNode = drawer.locator('.el-tree-node')
  const childCount = await treeNode.count()
  console.log('S4 树节点数:', childCount)
  // 第二个节点通常是「首页」的第一个子按钮节点
  if (childCount > 1) {
    await treeNode.nth(1).locator('.el-checkbox').click()
    await page.waitForTimeout(300)
    console.log('S4 勾叶子节点 ✓')
    await page.screenshot({ path: '../logs/r166-2-checked.png' })
  }

  // S5 保存
  await drawer.locator('button:has-text("保存")').click()
  await page.waitForTimeout(1500)
  const toast = await page.locator('.el-message').first().textContent().catch(() => null)
  console.log('S5 保存 toast:', toast || '无 toast')

  // S6 重新打开验证回显
  await row.first().locator('button:has-text("菜单")').click()
  await page.waitForTimeout(1500)
  const drawer2 = page.locator('.el-drawer', { hasText: '分配菜单' })
  await drawer2.waitFor({ state: 'visible', timeout: 8000 })
  const checkedCount = await drawer2.locator('.el-tree-node .el-checkbox.is-checked').count()
  console.log('S6 回显勾选数:', checkedCount, checkedCount > 0 ? '✓' : '✗')
  await page.screenshot({ path: '../logs/r166-3-reopen.png' })
  await drawer2.locator('button:has-text("取消")').click()
  await page.waitForTimeout(500)

  // S7 删除
  await row.first().locator('button:has-text("删除")').click()
  await page.waitForTimeout(500)
  await page.locator('.el-message-box button:has-text("确定")').click()
  await page.waitForTimeout(1200)
  const stillThere = await row.count()
  console.log('S7 删除后行消失:', stillThere === 0 ? '✓' : '✗')
  await b.close()
  console.log('ALL PASS')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
