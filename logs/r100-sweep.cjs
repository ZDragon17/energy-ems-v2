// R100: 全站 console.warn/error 扫描（每页停留 2s，admin 超管视角）
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const pw = fs.readFileSync('.env', 'utf8').split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

// router 全量页面（44 项剔除 login/scene/首页根/通配 404；devices/:id 取样两台真实设备）
const PAGES = [
  '/platform', '/platform/tenants', '/strategy/energy-storage', '/energy/analysis',
  '/revenue/report', '/compute/points', '/alert/center', '/workorders',
  '/asset/sites', '/asset/devices', '/admin/licenses', '/admin/users', '/admin/roles',
  '/admin/menus', '/admin/alert-templates', '/admin/tariff-templates', '/admin/operation-logs',
  '/admin/products', '/alert/rules', '/org/users', '/org/roles', '/org/user-sites',
  '/asset/tariff', '/reports', '/carbon', '/demand', '/oneline', '/oneline-view',
  '/admin/dashboard-designer', '/devices/200', '/devices/203', '/evcs/dashboard',
  '/evcs/chargers', '/evcs/storage', '/evcs/revenue', '/asset/wizard',
  '/vpp/signing', '/vpp/dispatch', '/vpp/settlement', '/bigscreen'
];

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  const report = {};
  let current = null;
  page.on('console', (msg) => {
    if (msg.type() === 'warning' || msg.type() === 'error') {
      (report[current] ||= []).push({ t: msg.type(), m: msg.text().slice(0, 300) });
    }
  });
  page.on('pageerror', (err) => {
    (report[current] ||= []).push({ t: 'pageerror', m: String(err).slice(0, 300) });
  });

  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(2000);

  for (const p of PAGES) {
    current = p;
    try {
      await page.goto('http://localhost:5173' + p, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(2000);
      console.log('VISITED', p, (report[p] || []).length + ' msgs');
    } catch (e) {
      (report[p] ||= []).push({ t: 'nav-error', m: String(e).slice(0, 200) });
      console.log('NAV_FAIL', p);
    }
  }
  fs.writeFileSync('logs/r100-console-report.json', JSON.stringify(report, null, 1));
  // 汇总
  let total = 0;
  const byType = {};
  for (const [p, msgs] of Object.entries(report)) for (const m of msgs) { total++; byType[m.t] = (byType[m.t] || 0) + 1; }
  console.log('TOTAL_PAGES=' + PAGES.length, 'PAGES_WITH_MSGS=' + Object.keys(report).length, 'TOTAL_MSGS=' + total, JSON.stringify(byType));
  await browser.close();
})();
