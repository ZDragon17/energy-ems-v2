// R93: 收益构成分解饼图全零/无账单空态语义复现
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');

const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const env = require('fs').readFileSync('.env', 'utf8');
const adminPw = env.split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

async function login(page, username, pw) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', username);
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1500);
}

async function capture(page, tag) {
  await page.goto('http://localhost:5173/revenue/report', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(3000);
  const state = await page.evaluate(() => {
    const cards = Array.from(document.querySelectorAll('.chart-card'));
    const pie = cards.find((c) => (c.textContent || '').includes('收益构成分解'));
    const emptyDesc = pie ? pie.querySelector('.el-empty__description')?.textContent?.trim() : null;
    const detail = document.querySelector('.detail-head');
    const desc = Array.from(document.querySelectorAll('.el-descriptions__cell')).map((c) => c.textContent.trim());
    return { pieEmpty: !!pie && !!pie.querySelector('.el-empty'), emptyDesc, detailTitle: detail?.textContent?.trim() ?? null, desc: desc.slice(0, 8) };
  });
  console.log(tag + '>>>', JSON.stringify(state));
  await page.screenshot({ path: 'logs/r93-' + tag + '.png', fullPage: true });
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  // 对照组：tenant1 admin（有 2026-10 账单、非零收益）
  await login(page, 'admin', adminPw);
  await capture(page, 't1-admin-nonzero');
  // 实验组：tenant3（revenue 模块已开通、无任何月账单 → 后端固定返回当月全 0）
  await login(page, 'test_a_admin', 'r93pass123');
  await capture(page, 't3-nobill');
  await browser.close();
})();
