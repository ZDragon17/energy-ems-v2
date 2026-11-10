// R97: 下发指令参数 JSON 嵌套对象/数组/深层级校验与错误反馈实测
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const pw = fs.readFileSync('.env', 'utf8').split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

async function login(page) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1500);
}

async function toasts(page) {
  return page.evaluate(() => Array.from(document.querySelectorAll('.el-message')).map((n) => n.textContent.trim()));
}

async function sendCmd(page, funcCode, params, shot) {
  const card = page.locator('.dd-card', { hasText: '远程指令' });
  await card.locator('input').nth(0).fill(funcCode);
  const paramInput = card.locator('input').nth(1);
  if (params === null) await paramInput.fill('');
  else await paramInput.fill(params);
  await card.locator('button', { hasText: '下发指令' }).click();
  await page.waitForTimeout(600);
  // 二次确认弹窗只在通过前端校验后出现
  const hasConfirm = await page.locator('.el-message-box').count();
  if (hasConfirm) {
    await page.locator('.el-message-box__btns button').last().click();
    await page.waitForTimeout(1500);
  }
  const result = await page.evaluate(() => {
    const alertEl = Array.from(document.querySelectorAll('.el-alert')).find((a) => a.textContent.includes('指令'));
    return alertEl ? alertEl.textContent.trim().replace(/\s+/g, ' ').slice(0, 160) : null;
  });
  console.log('CASE[' + funcCode + '][' + (params === null ? 'empty' : params.slice(0, 24) + (params.length > 24 ? '…' : '')) + ']>>>');
  console.log('  confirmShown=', hasConfirm > 0, ' toast=', JSON.stringify(await toasts(page)), ' result=', JSON.stringify(result));
  if (shot) await page.screenshot({ path: shot });
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);

  // 1) MQTT 设备 203：嵌套对象（含数组+布尔+多层对象）
  await page.goto('http://localhost:5173/devices/203', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2000);
  await sendCmd(page, 'R97TEST', '{"limitKw":50,"cfg":{"group":{"items":[1,2,{"deep":true}]}}}', 'logs/r97-1-nested-ok.png');
  // 2) 顶层数组：前端 JSON.parse 通过，后端应拒绝
  await sendCmd(page, 'R97TEST', '[1,2,3]', 'logs/r97-2-array-reject.png');
  // 3) 标量：前端通过，后端应拒绝
  await sendCmd(page, 'R97TEST', '123', 'logs/r97-3-scalar-reject.png');
  // 4) 60 层深嵌套
  let deep = '1';
  for (let i = 0; i < 60; i++) deep = '{"a":' + deep + '}';
  await sendCmd(page, 'R97TEST', deep, 'logs/r97-4-deep-ok.png');
  // 5) 非法 JSON：前端拦截，无二次确认
  await sendCmd(page, 'R97TEST', '{bad', 'logs/r97-5-badjson.png');

  // 6) Modbus 设备 200：合法嵌套 JSON 但功能码无物模型映射 → 编码层拒绝反馈
  await page.goto('http://localhost:5173/devices/200', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2000);
  await sendCmd(page, 'R97TEST', '{"limitKw":50,"cfg":{"group":{"items":[1,2,{"deep":true}]}}}', 'logs/r97-6-modbus-reject.png');

  await browser.close();
})();
