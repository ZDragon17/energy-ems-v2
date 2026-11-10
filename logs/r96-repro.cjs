// R96: 转工单确认弹窗超长告警摘要（255 字符 CJK / 255 字符无空格 ASCII）布局实测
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

async function probeDialog(page) {
  return page.evaluate(() => {
    const box = document.querySelector('.el-message-box');
    if (!box) return null;
    const r = box.getBoundingClientRect();
    const msg = box.querySelector('.el-message-box__message');
    const btns = Array.from(box.querySelectorAll('button')).map((b) => {
      const br = b.getBoundingClientRect();
      return { t: b.textContent.trim(), inViewport: br.top >= 0 && br.bottom <= window.innerHeight && br.left >= 0 && br.right <= window.innerWidth };
    });
    return {
      boxRect: { w: Math.round(r.width), h: Math.round(r.height), top: Math.round(r.top), bottom: Math.round(r.bottom), left: Math.round(r.left), right: Math.round(r.right) },
      viewport: { w: window.innerWidth, h: window.innerHeight },
      boxOverflowViewport: r.bottom > window.innerHeight || r.right > window.innerWidth,
      overlayScrollable: (() => { const o = document.querySelector('.el-overlay-message-box'); return o ? (o.scrollHeight > o.clientHeight) : null; })(),
      msgOverflowX: msg ? msg.scrollWidth > msg.clientWidth : null,
      msgClientW: msg ? msg.clientWidth : null,
      msgTextLen: msg ? msg.textContent.length : null,
      btns
    };
  });
}

async function transferRow(page, head, shot) {
  const row = page.locator('tr', { hasText: head }).first();
  await row.scrollIntoViewIfNeeded();
  await row.locator('button', { hasText: '转工单' }).click();
  await page.waitForSelector('.el-message-box', { timeout: 5000 });
  await page.waitForTimeout(400);
  const info = await probeDialog(page);
  console.log('DIALOG[' + head.slice(0, 8) + ']>>>', JSON.stringify(info));
  await page.screenshot({ path: shot });
  await page.keyboard.press('Escape');
  await page.waitForTimeout(400);
}

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);
  await page.goto('http://localhost:5173/alert/center', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2500);
  // 状态筛选：活动告警；行内搜测试前缀确认存在
  const rows = await page.evaluate(() => Array.from(document.querySelectorAll('tr')).map((r) => r.textContent.slice(0, 30)).filter((t) => t.includes('设备通讯中断') || t.includes('SN-ERR')));
  console.log('ROWS>>>', JSON.stringify(rows));
  await transferRow(page, '设备通讯中断，遥测数据停止更新，请尽快安排运维人员到现场检查通讯链路与设备运行状态并处理。', 'logs/r96-cjk-dialog.png');
  await transferRow(page, 'SN-ERR-', 'logs/r96-ascii-dialog.png');
  await browser.close();
})();
