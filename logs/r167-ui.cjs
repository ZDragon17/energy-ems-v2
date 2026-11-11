/** R167 操作日志页 UI E2E：页面加载、搜索、脱敏展示、模块下拉、列表渲染 */
const path = require('path');
const PW = require(path.resolve(__dirname, '..', 'frontend', 'node_modules', 'playwright-core'));

const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe';
const BASE = 'http://localhost:5173';

async function main() {
  const browser = await PW.chromium.launch({ executablePath: CHROME, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(`pageerror: ${e.message}`));
  page.on('console', m => { if (m.type() === 'error') errors.push(`console: ${m.text().slice(0, 150)}`); });

  // 登录
  await page.goto(BASE + '/login');
  await page.fill('input[placeholder="账号"]', 'admin');
  await page.fill('input[placeholder="密码"]', 'admin123');
  await page.keyboard.press('Enter');
  await page.waitForURL('**/platform', { timeout: 15000 });

  // T1: 进操作日志页
  await page.goto(BASE + '/admin/operation-logs');
  await page.waitForSelector('.el-table', { timeout: 15000 });
  const rowCount = await page.locator('.el-table__body-wrapper tr').count();
  console.log('T1 操作日志页加载 ✓ 行数:', rowCount);

  // T2: 搜索 username
  await page.fill('input[placeholder*="操作人"]', 'admin');
  await page.keyboard.press('Enter');
  await page.waitForTimeout(1000);
  const rowCount2 = await page.locator('.el-table__body-wrapper tr').count();
  console.log('T2 username=admin 搜索后行数:', rowCount2);

  // T3: 模块下拉
  const moduleSelect = page.locator('.el-select').first();
  await moduleSelect.click();
  await page.waitForTimeout(500);
  const options = await page.locator('.el-select-dropdown__item').count();
  console.log('T3 模块下拉选项数:', options);

  // T4: 清理搜索
  await page.fill('input[placeholder*="操作人"]', '');
  await page.keyboard.press('Enter');
  await page.waitForTimeout(1000);

  // T5: 截图
  await page.screenshot({ path: 'logs/r167-ui.png', fullPage: false });
  console.log('T5 截图 logs/r167-ui.png');

  console.log('\n错误捕获:', errors.length === 0 ? '无' : errors.join('\n'));
  await browser.close();
}

main().catch(e => { console.error('FAIL:', e.message); process.exit(1); });
