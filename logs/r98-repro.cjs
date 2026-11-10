// R98: 站点删除确认框文案实证（有设备站点取消 / 空站点删除）
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const http = require('http');
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const pw = fs.readFileSync('.env', 'utf8').split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

function req(method, path, body, token) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null;
    const r = http.request({ host: 'localhost', port: 8081, path: '/api' + path, method,
      headers: Object.assign({ 'Content-Type': 'application/json' },
        data ? { 'Content-Length': Buffer.byteLength(data) } : {},
        token ? { Authorization: 'Bearer ' + token } : {}) },
      (res) => { let b = ''; res.on('data', (c) => b += c); res.on('end', () => resolve({ s: res.statusCode, b })); });
    r.on('error', reject);
    if (data) r.write(data);
    r.end();
  });
}

async function login(page) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1500);
}

async function dialogText(page) {
  return page.evaluate(() => {
    const box = document.querySelector('.el-message-box');
    return box ? { text: box.textContent.replace(/\s+/g, ' ').trim(), confirmBtn: box.querySelector('.el-message-box__btns .el-button--primary')?.textContent.trim() } : null;
  });
}

async function openDeleteDialog(page, siteName) {
  const row = page.locator('tr', { hasText: siteName }).first();
  await row.scrollIntoViewIfNeeded();
  await row.locator('button', { hasText: '删除' }).click();
  await page.waitForSelector('.el-message-box', { timeout: 5000 });
  await page.waitForTimeout(300);
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);

  // ① 有设备的站点（全链路测试站，站内多台在线设备）：打开确认框 → 截图 → 一律取消
  await page.goto('http://localhost:5173/asset/sites', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2500);
  const withDevices = page.locator('tr', { hasText: '全链路测试站' }).first();
  const name1 = (await withDevices.textContent()).slice(0, 30).trim();
  await openDeleteDialog(page, '全链路测试站');
  console.log('DIALOG_WITH_DEVICES>>>', JSON.stringify(await dialogText(page)));
  await page.screenshot({ path: 'logs/r98-1-with-devices-dialog.png' });
  await page.locator('.el-message-box__btns button', { hasText: '取消' }).click();
  await page.waitForTimeout(500);
  const stillThere = await page.locator('tr', { hasText: '全链路测试站' }).count();
  console.log('CANCELLED_SITE_STILL_LISTED>>>', stillThere > 0);

  // ② 空站点：API 建站 → UI 删除确认框（新文案）→ 确认删除 → 行消失
  const l = await req('POST', '/auth/login', { username: 'admin', password: pw });
  const token = JSON.parse(l.b).data?.token;
  const created = await req('POST', '/sites', { name: 'R98空站测试', type: 'factory', address: '测试地址', capacityKw: 10, status: 1 }, token);
  const body = JSON.parse(created.b);
  if (body.code !== 0) { console.log('CREATE_FAIL>>>', created.b.slice(0, 200)); await browser.close(); return; }
  const siteId = body.data?.id;
  console.log('CREATED_SITE_ID>>>', siteId);
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2500);
  await openDeleteDialog(page, 'R98空站测试');
  console.log('DIALOG_EMPTY_SITE>>>', JSON.stringify(await dialogText(page)));
  await page.screenshot({ path: 'logs/r98-2-empty-site-dialog.png' });
  await page.locator('.el-message-box__btns button', { hasText: '删除' }).click();
  await page.waitForTimeout(1500);
  console.log('TOAST>>>', JSON.stringify(await page.evaluate(() => Array.from(document.querySelectorAll('.el-message')).map((n) => n.textContent.trim()))));
  const gone = await page.locator('tr', { hasText: 'R98空站测试' }).count();
  console.log('EMPTY_SITE_DELETED_FROM_LIST>>>', gone === 0);
  await page.screenshot({ path: 'logs/r98-3-empty-site-deleted.png' });

  // ③ DB 清理软删残留行（测试数据）
  const chk = await req('GET', '/sites?page=1&size=100', null, token);
  console.log('LIST_AFTER>>>', (JSON.parse(chk.b).data?.records || JSON.parse(chk.b).data || []).filter((s) => s.name && s.name.includes('R98')).length, 'rows named R98');
  await browser.close();
  console.log('SITE_ID_FOR_DB_CLEANUP>>>', siteId);
})();
