// R94: 报表中心「生成预览」后切换站点/模板，预览区残留检查
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');

const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const env = fs.readFileSync('.env', 'utf8');
const pw = env.split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

async function login(page) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1500);
}

async function snapshot(page, tag) {
  const s = await page.evaluate(() => {
    const card = document.querySelector('.el-card');
    const table = card ? card.querySelector('.el-table') : null;
    const firstRow = table ? (table.querySelector('.el-table__body tr')?.textContent || '').replace(/\s+/g, ' ').slice(0, 80) : null;
    const hasTable = !!table && !!table.querySelector('.el-table__body tr');
    const empty = card ? (card.querySelector('.el-empty__description')?.textContent?.trim() || null) : null;
    const alerts = card ? Array.from(card.querySelectorAll('.el-alert__title')).map((a) => a.textContent.trim()) : [];
    const tpls = card ? Array.from(card.querySelectorAll('.toolbar .el-select')).map((s2) => s2.textContent.trim()) : [];
    const btnLoading = !!card?.querySelector('.toolbar button.is-loading');
    return { hasTable, firstRow, empty, alerts, tpls, btnLoading };
  });
  console.log(tag + '>>>', JSON.stringify(s));
  await page.screenshot({ path: 'logs/r94-' + tag + '.png' });
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);
  await page.goto('http://localhost:5173/reports', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(3500);
  await snapshot(page, 's1-initial');

  // S1b: 切到 宝安智造产业园储能站(200，租户1，有模板5/R94TEMP) → 自动预览
  await page.locator('.toolbar .el-select').first().click();
  await page.waitForTimeout(500);
  await page.locator('.el-select-dropdown__item', { hasText: '宝安智造产业园储能站' }).first().click();
  await page.waitForTimeout(2500);
  await snapshot(page, 's1b-site200-auto');

  // S2: 切换模板到 R94TEMP → 预览区应清空
  await page.locator('.toolbar .el-select').nth(1).click();
  await page.waitForTimeout(500);
  await page.locator('.el-select-dropdown__item', { hasText: 'R94TEMP' }).first().click();
  await page.waitForTimeout(800);
  await snapshot(page, 's2-template-switched');

  // S3: 生成预览 → R94TEMP 数据
  await page.locator('.toolbar button', { hasText: '生成预览' }).click();
  await page.waitForTimeout(2000);
  await snapshot(page, 's3-preview-temp10');

  // S4: 切回运行日报 → 应清空
  await page.locator('.toolbar .el-select').nth(1).click();
  await page.waitForTimeout(500);
  await page.locator('.el-select-dropdown__item', { hasText: '运行日报' }).first().click();
  await page.waitForTimeout(800);
  await snapshot(page, 's4-back-template5');

  // S5: 故障注入——预览接口 500，改日期范围触发自动 reload → 旧数据/错误可见性
  await page.route('**/api/reports/*/preview*', (route) => route.fulfill({ status: 500, contentType: 'application/json', body: '{"code":500,"message":"mock failure"}' }));
  // 先重新生成一次成功数据（切回模板后当前为空，先生成成功基线）
  await page.locator('.toolbar button', { hasText: '生成预览' }).click();
  await page.waitForTimeout(2000);
  await snapshot(page, 's5-baseline-ok');
  // 注入后改日期（el-date-picker @change 自动 reload）
  await page.locator('.toolbar .el-date-editor').click();
  await page.waitForTimeout(600);
  // 选一个不同范围：点两个日期格（相对位置）—直接用 fill 输入
  const dpInput = page.locator('.toolbar .el-date-editor input').first();
  await dpInput.fill('2026-10-25');
  await page.locator('.toolbar .el-date-editor input').nth(1).fill('2026-11-01');
  await page.keyboard.press('Enter');
  await page.waitForTimeout(2500);
  await snapshot(page, 's6-error-injected');

  // S7: 解除注入恢复
  await page.unroute('**/api/reports/*/preview*');
  await page.locator('.toolbar button', { hasText: '生成预览' }).click();
  await page.waitForTimeout(2000);
  await snapshot(page, 's7-recovered');

  await browser.close();
})();
