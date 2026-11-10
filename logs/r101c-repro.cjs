// R101 (redo): 投资回收 tab 三态（null/0/正常）+ 200 站 0 投资额正收益除零验证
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const { execSync } = require('child_process');

const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const env = fs.readFileSync('D:/orcaworkspaces/energy-ems-v2/.env', 'utf8');
const pw = env.split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];
const dbpw = env.split('DB_PASSWORD=')[1].split(/\r?\n/)[0];
const ROOT = 'D:/orcaworkspaces/energy-ems-v2';

function db(sql) {
  return execSync(`java -cp ".;C:/Users/27374/.m2/repository/org/postgresql/postgresql/42.7.14/postgresql-42.7.14.jar" -DDB_URL_CLEAN="jdbc:postgresql://localhost:5432/energy_ems" -DDB_USER_CLEAN=energy -DDB_PASS_CLEAN="${dbpw}" DbExec "${sql}"`, { cwd: ROOT + '/logs', encoding: 'utf8' });
}

async function login(page) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1200);
}

async function snapshot(page, tag) {
  await page.goto('http://localhost:5173/revenue/report', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1800);
  await page.locator('.el-tabs__item', { hasText: '投资回收' }).click();
  // 等所有行请求完成（loading 遮罩消失）
  await page.waitForTimeout(2500);
  const out = await page.evaluate(async () => {
    const t = (localStorage.getItem('ems_token') || '').replace(/"/g, '');
    const api = {};
    for (const id of [205, 200]) {
      const r = await fetch('/api/revenue/investment?siteId=' + id, { headers: { Authorization: 'Bearer ' + t } });
      api[id] = await r.json();
    }
    const rows = Array.from(document.querySelectorAll('.el-table__body tr')).map((tr) => ({
      cells: Array.from(tr.querySelectorAll('td')).map((td) => td.textContent.trim().replace(/\s+/g, ' ')),
      hasLink: !!tr.querySelector('a')
    }));
    return { api, rows };
  });
  console.log(tag + '>>> ' + JSON.stringify(out));
  await page.screenshot({ path: ROOT + '/logs/r101c-' + tag + '.png', fullPage: false });
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  const issues = [];
  page.on('pageerror', (e) => issues.push('pageerror: ' + e.message));
  page.on('console', (m) => { if (m.type() === 'error' || m.type() === 'warning') issues.push(m.type() + ': ' + m.text()); });
  try {
    db('update site set initial_investment = 800000.00 where id = 205');
    db('update site set initial_investment = 920000.00 where id = 200');
    await login(page);
    await snapshot(page, 's1-baseline');

    db('update site set initial_investment = null where id = 205');
    await snapshot(page, 's2-205-null');

    db('update site set initial_investment = 0 where id = 205');
    await snapshot(page, 's3-205-zero');

    db('update site set initial_investment = 800000.00 where id = 205');
    db('update site set initial_investment = 0 where id = 200');
    await snapshot(page, 's4-200-zero-with-revenue');

    console.log('CONSOLE_ISSUES=' + JSON.stringify(issues));
  } finally {
    // 无论中断与否都还原（幂等）
    try { db('update site set initial_investment = 800000.00 where id = 205'); } catch (e) { console.error('restore205 failed', e.message); }
    try { db('update site set initial_investment = 920000.00 where id = 200'); } catch (e) { console.error('restore200 failed', e.message); }
    console.log('RESTORED=205:800000,200:920000');
    await browser.close();
  }
})();
