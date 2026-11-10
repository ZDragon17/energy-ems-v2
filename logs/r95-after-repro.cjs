// R95 phase B (after fix): open /bigscreen with fixed code, drag card + publish,
// wait 70s WITHOUT refreshing /bigscreen, verify layout auto-updates, then restore baseline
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

async function dragCardTo(page, tx, ty) {
  const cur = await cardPos(page);
  if (!cur) throw new Error('no card');
  // designer 内部除以 scale，画布位移 = 屏幕位移/scale；先按 scale=1 试拖，读结果再补偿一次
  await dragCard(page, tx - cur.x, ty - cur.y);
  let p = await cardPos(page);
  if (Math.abs(p.x - tx) > 4 || Math.abs(p.y - ty) > 4) {
    // 一次补偿：按实际缩放比换算
    const sx = (p.x - cur.x) / (tx - cur.x || 1), sy = (p.y - cur.y) / (ty - cur.y || 1);
    await dragCard(page, Math.round((tx - p.x) * sx), Math.round((ty - p.y) * sy));
    p = await cardPos(page);
  }
  return p;
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });

  // page2：常驻大屏（固定代码已生效；后续绝不刷新）
  const page2 = await browser.newPage();
  await login(page2);
  await page2.goto('http://localhost:5173/bigscreen', { waitUntil: 'domcontentloaded' });
  await page2.waitForTimeout(3500);
  const base = await fp(page2);
  console.log('P2_BASELINE>>>', JSON.stringify(base));
  await page2.screenshot({ path: 'logs/r95-after-1-baseline.png' });

  // page1：拖动第一张卡到 (450,200) 并发布
  const page1 = await browser.newPage();
  await login(page1);
  await page1.goto('http://localhost:5173/admin/dashboard-designer', { waitUntil: 'domcontentloaded' });
  await page1.waitForTimeout(3000);
  const p1 = await dragCardTo(page1, 450, 200);
  console.log('P1_CARD_DRAGGED>>>', JSON.stringify(p1));
  await page1.screenshot({ path: 'logs/r95-after-2-dragged.png' });
  await page1.locator('button', { hasText: '发布' }).first().click();
  await page1.waitForTimeout(2000);
  console.log('P1_TOAST>>>', JSON.stringify(await page1.locator('.el-message').allInnerTexts().catch(() => [])));

  // page2 不刷新，等 70s，验证布局自动更新
  console.log('WAIT_70S>>>');
  await page2.waitForTimeout(70000);
  const after = await fp(page2);
  console.log('P2_AFTER_70S_NO_REFRESH>>>', JSON.stringify(after));
  await page2.screenshot({ path: 'logs/r95-after-3-updated.png' });
  const c1 = after[0];
  console.log('FIX_APPLIED>>>', c1.x === 450 && c1.y === 200);

  // 恢复基线：拖回 (24,96)，保存草稿 + 发布（draft/published 双基线）
  const back = await dragCardTo(page1, 24, 96);
  console.log('P1_CARD_RESTORED>>>', JSON.stringify(back));
  await page1.locator('button', { hasText: '保存草稿' }).click();
  await page1.waitForTimeout(1500);
  await page1.locator('button', { hasText: '发布' }).first().click();
  await page1.waitForTimeout(2000);
  const restoredShot = await cardPos(page1);
  console.log('P1_RELOAD_CHECK>>>');
  await page1.reload({ waitUntil: 'domcontentloaded' });
  await page1.waitForTimeout(3000);
  const verify = await cardPos(page1);
  console.log('P1_CARD_AFTER_RELOAD>>>', JSON.stringify(verify));
  await page1.screenshot({ path: 'logs/r95-after-4-restored.png' });
  await browser.close();
})();
