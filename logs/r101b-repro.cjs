// R101b: 0 投资额 + 正收益 → 回收期显示验证（site 200 临时置 0）
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const { execSync } = require('child_process');
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const env = fs.readFileSync('.env', 'utf8');
const pw = env.split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];
const dbpw = env.split('DB_PASSWORD=')[1].split(/\r?\n/)[0];
function db(sql) {
  execSync(`java -cp ".;C:/Users/27374/.m2/repository/org/postgresql/postgresql/42.7.14/postgresql-42.7.14.jar" -DDB_URL_CLEAN="jdbc:postgresql://localhost:5432/energy_ems" -DDB_USER_CLEAN=energy -DDB_PASS_CLEAN="${dbpw}" DbExec "${sql}"`, { cwd: 'D:/orcaworkspaces/energy-ems-v2/logs' });
}
(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"]', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1200);
  const token = await page.evaluate(() => (localStorage.getItem('ems_token') || '').replace(/"/g, ''));
  const api = await page.evaluate(async (t) => (await (await fetch('/api/revenue/investment?siteId=200', { headers: { Authorization: 'Bearer ' + t } })).json()), token);
  console.log('BEFORE>>>', JSON.stringify(api));

  db('update site set initial_investment = 0 where id = 200');
  await page.goto('http://localhost:5173/revenue/report', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2000);
  await page.locator('.el-tabs__item', { hasText: '投资回收' }).click();
  await page.waitForTimeout(2500);
  const api2 = await page.evaluate(async (t) => (await (await fetch('/api/revenue/investment?siteId=200', { headers: { Authorization: 'Bearer ' + t } })).json()), token);
  const row = await page.evaluate(() => {
    const tr = Array.from(document.querySelectorAll('.el-table__body tr')).find((r) => r.textContent.includes('宝安智造'));
    return tr ? Array.from(tr.querySelectorAll('td')).map((td) => td.textContent.trim().replace(/\s+/g, ' ')) : null;
  });
  console.log('ZERO>>>', JSON.stringify(api2), JSON.stringify(row));
  await page.screenshot({ path: 'logs/r101-s5-zero-with-revenue.png' });

  db('update site set initial_investment = 920000.00 where id = 200');
  await browser.close();
})();
