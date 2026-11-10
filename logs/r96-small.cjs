// R96 extra: worst-case small viewport probe (800x500)
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const pw = fs.readFileSync('.env', 'utf8').split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage({ viewport: { width: 800, height: 500 } });
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1200);
  await page.goto('http://localhost:5173/alert/center', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2500);
  const row = page.locator('tr', { hasText: '设备通讯中断' }).first();
  await row.scrollIntoViewIfNeeded();
  await row.locator('button', { hasText: '转工单' }).click();
  await page.waitForSelector('.el-message-box', { timeout: 5000 });
  await page.waitForTimeout(400);
  const info = await page.evaluate(() => {
    const box = document.querySelector('.el-message-box');
    const r = box.getBoundingClientRect();
    const btns = Array.from(box.querySelectorAll('button')).map((b) => {
      const br = b.getBoundingClientRect();
      return { t: b.textContent.trim(), inViewport: br.top >= 0 && br.bottom <= window.innerHeight && br.right <= window.innerWidth };
    });
    return { box: { w: Math.round(r.width), h: Math.round(r.height), top: Math.round(r.top), bottom: Math.round(r.bottom), right: Math.round(r.right) }, viewport: { w: innerWidth, h: innerHeight }, btns, overlayScrollable: (() => { const o = document.querySelector('.el-overlay-message-box'); return o ? o.scrollHeight > o.clientHeight : null; })() };
  });
  console.log('SMALL_VIEWPORT>>>', JSON.stringify(info));
  await page.screenshot({ path: 'logs/r96-small-vp.png' });
  await page.keyboard.press('Escape');
  await browser.close();
})();
