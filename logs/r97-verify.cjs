// R97 verify fix: after successful send, blocked invalid-JSON attempt must clear result banner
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

async function state(page) {
  return page.evaluate(() => {
    const alertEl = Array.from(document.querySelectorAll('.el-alert')).find((a) => a.textContent.includes('指令'));
    return {
      banner: alertEl ? alertEl.textContent.trim().replace(/\s+/g, ' ').slice(0, 80) : null,
      queryRowVisible: !!Array.from(document.querySelectorAll('button')).find((b) => b.textContent.includes('查询执行结果'))
    };
  });
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);
  await page.goto('http://localhost:5173/devices/203', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2000);
  const card = page.locator('.dd-card', { hasText: '远程指令' });

  // 1) 成功下发一次（产生结果条 + 查询行）
  await card.locator('input').nth(0).fill('R97TEST');
  await card.locator('input').nth(1).fill('{"ok":1}');
  await card.locator('button', { hasText: '下发指令' }).click();
  await page.waitForTimeout(600);
  await page.locator('.el-message-box__btns button').last().click();
  await page.waitForTimeout(1500);
  console.log('AFTER_SEND>>>', JSON.stringify(await state(page)));

  // 2) 非法 JSON 被拦截：结果条应消失，查询行保留，toast 警告
  await card.locator('input').nth(1).fill('{bad');
  await card.locator('button', { hasText: '下发指令' }).click();
  await page.waitForTimeout(800);
  const blocked = await state(page);
  const toast = await page.evaluate(() => Array.from(document.querySelectorAll('.el-message')).map((n) => n.textContent.trim()));
  console.log('AFTER_BLOCKED>>>', JSON.stringify({ ...blocked, toast }));
  await page.screenshot({ path: 'logs/r97-7-fix-verified.png' });
  await browser.close();
})();
