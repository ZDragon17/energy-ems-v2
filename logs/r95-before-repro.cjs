// R95 phase A (before fix): open /bigscreen, drag card in designer + publish,
// wait 70s WITHOUT refreshing /bigscreen, verify layout stays stale (defect)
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
  await page.waitForTimeout(1200);
}

// bigscreen 页：读每张卡的渲染位置（无刷新下的布局指纹）
async function fp(page) {
  return page.evaluate(() => Array.from(document.querySelectorAll('.bs-body > div')).map((d) => {
    const s = getComputedStyle(d);
    const h3 = d.querySelector('h3');
    return { t: h3 ? h3.textContent.trim().slice(0, 6) : '', x: Math.round(parseFloat(s.left)), y: Math.round(parseFloat(s.top)) };
  }));
}

async function cardPos(page) {
  return page.evaluate(() => {
    const el = document.querySelector('.design-card');
    return el ? { x: Math.round(parseFloat(el.style.left)), y: Math.round(parseFloat(el.style.top)) } : null;
  });
}

async function dragCard(page, dx, dy) {
  const el = page.locator('.design-card').first();
  const box = await el.boundingBox();
  if (!box) throw new Error('no card box');
  await page.mouse.move(box.x + box.width / 2, box.y + 20);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2 + dx, box.y + 20 + dy, { steps: 10 });
  await page.mouse.up();
  await page.waitForTimeout(400);
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });

  // page2：常驻大屏（后续绝不刷新）
  const page2 = await browser.newPage();
  await login(page2);
  await page2.goto('http://localhost:5173/bigscreen', { waitUntil: 'domcontentloaded' });
  await page2.waitForTimeout(3500);
  const base = await fp(page2);
  console.log('P2_BASELINE>>>', JSON.stringify(base));
  await page2.screenshot({ path: 'logs/r95-before-1-baseline.png' });

  // page1：设计器拖动第一张卡 + 发布
  const page1 = await browser.newPage();
  await login(page1);
  await page1.goto('http://localhost:5173/admin/dashboard-designer', { waitUntil: 'domcontentloaded' });
  await page1.waitForTimeout(3000);
  console.log('P1_CARD_BEFORE>>>', JSON.stringify(await cardPos(page1)));
  await dragCard(page1, 120, 90);
  const afterDrag = await cardPos(page1);
  console.log('P1_CARD_AFTER_DRAG>>>', JSON.stringify(afterDrag));
  await page1.screenshot({ path: 'logs/r95-before-2-dragged.png' });
  await page1.locator('button', { hasText: '发布' }).first().click();
  await page1.waitForTimeout(2000);
  console.log('P1_TOAST>>>', JSON.stringify(await page1.locator('.el-message').allInnerTexts().catch(() => [])));

  // page2 不刷新，等 70s（> 60s 数据轮询周期），观察布局是否变化
  console.log('WAIT_70S>>>');
  await page2.waitForTimeout(70000);
  const after = await fp(page2);
  console.log('P2_AFTER_70S_NO_REFRESH>>>', JSON.stringify(after));
  await page2.screenshot({ path: 'logs/r95-before-3-stale.png' });
  const stale = JSON.stringify(after) === JSON.stringify(base);
  console.log('DEFECT_STALE>>>', stale);
  await browser.close();
})();
