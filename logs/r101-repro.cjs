// R101: 投资回收 tab —— initialInvestment 为空/0 时的除零与文案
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

async function login(page) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1500);
}

async function openTab(page, tag) {
  await page.goto('http://localhost:5173/revenue/report', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2000);
  await page.locator('.el-tabs__item', { hasText: '投资回收' }).click();
  await page.waitForTimeout(2500);
  const api205 = await page.evaluate(async () => {
    const t = localStorage.getItem('ems_token') || '';
    const r = await fetch('/api/investment/205', { headers: { Authorization: 'Bearer ' + t.replace(/"/g, '') } });
    return await r.json();
  });
  const s = await page.evaluate(() => {
    const rows = Array.from(document.querySelectorAll('.el-table__body tr')).map((tr) =>
      Array.from(tr.querySelectorAll('td')).map((td) => td.textContent.trim().replace(/\s+/g, ' '))
    );
    return rows;
  });
  console.log(tag + '>>> API205=' + JSON.stringify(api205));
  console.log(tag + '>>> ROWS=' + JSON.stringify(s));
  await page.screenshot({ path: 'logs/r101-' + tag + '.png', fullPage: false });
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error' || m.type() === 'warning') errors.push(m.type() + ': ' + m.text()); });

  await login(page);
  await openTab(page, 's1-baseline');

  db('update site set initial_investment = null where id = 205');
  await openTab(page, 's2-null');

  db('update site set initial_investment = 0 where id = 205');
  await openTab(page, 's3-zero');

  db('update site set initial_investment = 800000.00 where id = 205');
  await openTab(page, 's4-restored');

  console.log('CONSOLE_ISSUES=' + JSON.stringify(errors));
  await browser.close();
})();
