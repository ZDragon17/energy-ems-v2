// R99: 登录页「场景记忆」换账号串号复验（ems_scene 按账号存）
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

async function loginAs(page, username, password) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', username);
  await page.fill('input[type="password"]', password);
  await page.keyboard.press('Enter');
  await page.waitForTimeout(2500);
}

async function state(page) {
  return page.evaluate(() => ({
    path: location.pathname,
    sceneMap: (() => { try { return JSON.parse(localStorage.getItem('ems_scene') || '{}'); } catch { return null; } })(),
    pickerCards: Array.from(document.querySelectorAll('.scene-card')).map((c) => c.textContent.trim().slice(0, 10))
  }));
}

async function logoutKeepScene(page) {
  // 清 token/user/菜单缓存，保留 ems_scene（真实登出行为：SCENE_KEY 不删）
  await page.evaluate(() => {
    ['ems_token', 'ems_user', 'ems_menu_paths', 'ems_menu_tree'].forEach((k) => localStorage.removeItem(k));
  });
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1200);
}

(async () => {
  // 建两个临时用户（tenant1，ops_viewer 角色）
  const l = await req('POST', '/auth/login', { username: 'admin', password: pw });
  const token = JSON.parse(l.b).data?.token;
  const ids = {};
  for (const u of ['r99tmpa', 'r99tmpb']) {
    const c = await req('POST', '/system/users', { username: u, nickname: 'R99临时-' + u, password: 'R99Tmp#1234', status: 1, roleIds: [3] }, token);
    const j = JSON.parse(c.b);
    console.log('CREATE_' + u + '>>>', c.s, j.code, j.message);
  }

  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();

  // A1: r99tmpa 首登 → 场景选择页 → 选储能
  await loginAs(page, 'r99tmpa', 'R99Tmp#1234');
  console.log('A1_FIRST_LOGIN>>>', JSON.stringify(await state(page)));
  await page.screenshot({ path: 'logs/r99-a1-picker.png' });
  const storageCard = page.locator('.scene-card', { hasText: '储能' }).first();
  await storageCard.click();
  await page.waitForTimeout(2000);
  console.log('A1_AFTER_PICK_STORAGE>>>', JSON.stringify(await state(page)));
  await logoutKeepScene(page);

  // A2: r99tmpa 再登 → 记忆命中，不弹选择页，直接进储能
  await loginAs(page, 'r99tmpa', 'R99Tmp#1234');
  console.log('A2_RELOGIN_MEMORY>>>', JSON.stringify(await state(page)));
  await page.screenshot({ path: 'logs/r99-a2-memory.png' });
  await logoutKeepScene(page);

  // B1: 换账号 r99tmpb → 必须弹选择页（不串号）→ 选充电
  await loginAs(page, 'r99tmpb', 'R99Tmp#1234');
  console.log('B1_OTHER_FIRST_LOGIN>>>', JSON.stringify(await state(page)));
  await page.screenshot({ path: 'logs/r99-b1-picker.png' });
  const evcsCard = page.locator('.scene-card', { hasText: '充电' }).first();
  await evcsCard.click();
  await page.waitForTimeout(2000);
  console.log('B1_AFTER_PICK_EVCS>>>', JSON.stringify(await state(page)));
  await logoutKeepScene(page);

  // B2: r99tmpb 再登 → 记忆命中进充电
  await loginAs(page, 'r99tmpb', 'R99Tmp#1234');
  console.log('B2_RELOGIN_MEMORY>>>', JSON.stringify(await state(page)));
  await logoutKeepScene(page);

  // A3: 回 r99tmpa → 仍直接进储能（A 记忆未被 B 覆盖）
  await loginAs(page, 'r99tmpa', 'R99Tmp#1234');
  console.log('A3_BACK_NO_CROSS>>>', JSON.stringify(await state(page)));
  await page.screenshot({ path: 'logs/r99-a3-no-cross.png' });
  await browser.close();

  // 清理临时用户
  const users = await req('GET', '/system/users?pageNum=1&pageSize=100&username=r99tmp', null, token);
  const rows = JSON.parse(users.b).data?.records || [];
  for (const r of rows) {
    const d = await req('DELETE', '/system/users/' + r.id, null, token);
    console.log('DELETE_' + r.username + '>>>', d.s, JSON.parse(d.b).code);
  }
})();
