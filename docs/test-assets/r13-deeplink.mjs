// R13: 路由深链 + 刷新状态恢复矩阵（Playwright 脚本，node 环境执行）
// 用法: node docs/test-assets/r13-deeplink.mjs
import { chromium } from 'playwright-core';

const BASE = 'http://localhost:5173';
// 44 条业务路由（404/login/scene 除外）+ 参数路由样例
const ROUTES = [
  '/dashboard', '/platform', '/platform/tenants', '/admin/users', '/admin/roles',
  '/admin/menus', '/admin/licenses', '/admin/products', '/admin/alert-templates',
  '/admin/tariff-templates', '/admin/operation-logs', '/admin/dashboard-designer',
  '/asset/sites', '/asset/devices', '/asset/tariff', '/asset/wizard',
  '/alert/center', '/alert/rules', '/strategy/energy-storage', '/energy/analysis',
  '/revenue/report', '/reports', '/carbon', '/compute/points', '/demand',
  '/oneline', '/oneline-view', '/evcs/dashboard', '/evcs/chargers', '/evcs/revenue',
  '/evcs/storage', '/vpp/signing', '/vpp/dispatch', '/vpp/settlement', '/workorders',
  '/org/users', '/org/roles', '/org/user-sites', '/devices/9601',
];

const results = [];
const browser = await chromium.launch();
const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
const page = await ctx.newPage();

// 登录保活
await page.goto(BASE + '/login');
await page.getByRole('textbox', { name: '账号' }).fill('admin');
const pw = (await import('node:fs')).readFileSync('../.env', 'utf-8')
  .split('\n').find(l => l.startsWith('E2E_ADMIN_PASSWORD='))?.split('=')[1];
await page.getByRole('textbox', { name: '密码' }).fill(pw);
await page.getByRole('button', { name: '登 录' }).click();
await page.waitForURL('**/platform', { timeout: 15000 });
console.log('login ok ->', page.url());

for (const route of ROUTES) {
  // 每条路由都直接 navigate（等效刷新深链），观察落地 URL 与页面标题
  const errors = [];
  const onPageError = e => errors.push(String(e).slice(0, 80));
  page.on('pageerror', onPageError);
  try {
    await page.goto(BASE + route, { waitUntil: 'domcontentloaded', timeout: 20000 });
    await page.waitForTimeout(800);
    const title = await page.title();
    const bodyText = (await page.locator('body').innerText().catch(() => '')).slice(0, 120);
    const landed = new URL(page.url()).pathname + new URL(page.url()).hash;
    const is404 = title.includes('页面不存在') || landed.includes('404');
    const isBlank = bodyText.trim().length < 10;
    results.push({ route, landed, title, is404, isBlank, errors: [...errors] });
    console.log((is404 || isBlank || errors.length ? 'WARN ' : 'OK   ') + route +
      ' -> ' + landed + ' | ' + title + (errors.length ? ' | pageerror: ' + errors[0] : ''));
  } catch (e) {
    results.push({ route, error: String(e).slice(0, 100) });
    console.log('ERR  ' + route + ' :: ' + String(e).slice(0, 100));
  }
  page.off('pageerror', onPageError);
}

const bad = results.filter(r => r.is404 || r.isBlank || (r.errors && r.errors.length) || r.error);
console.log('\ntotal=%d warn=%d' , results.length, bad.length);
await browser.close();
process.exit(0);
