// R100 debug2: sequential navigation SSE warnings with timing
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');
const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const pw = fs.readFileSync('.env', 'utf8').split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  let t0 = Date.now();
  page.on('console', (msg) => {
    if (msg.type() === 'warning' || msg.type() === 'error') console.log('T+' + (Date.now() - t0), msg.type(), msg.text().slice(0, 120));
  });
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForTimeout(3000);
  for (const p of ['/platform', '/asset/sites', '/reports', '/carbon']) {
    t0 = Date.now();
    await page.goto('http://localhost:5173' + p, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2500);
    console.log('--- navigated', p, '---');
  }
  await browser.close();
})();
