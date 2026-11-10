// R92: EVCS 定价抽屉「未配置(按 0 计)」站点首次配置定价——表单初始值与保存闭环
const { chromium } = require('D:/orcaworkspaces/energy-ems-v2/frontend/node_modules/playwright-core');
const fs = require('fs');

const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1208\\chrome-win64\\chrome.exe';
const env = fs.readFileSync('.env', 'utf8');
const pw = env.split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

async function login(page) {
  await page.goto('http://localhost:5173/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', pw);
  await page.keyboard.press('Enter');
  await page.waitForURL((u) => !u.pathname.includes('login'), { timeout: 15000 });
  await page.waitForTimeout(1500);
}

const lastMessage = (page) => page.evaluate(() =>
  Array.from(document.querySelectorAll('.el-message')).map((n) => n.textContent.trim()).join('|'));

const rowHas = (page, marker) => page.evaluate((m) => (document.body.textContent || '').includes(m), marker);

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);
  await page.goto('http://localhost:5173/asset/sites', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2500);

  // S1: 列表验证「全链路测试站」显示未配置(按 0 计)
  const body1 = await page.evaluate(() => (document.body.textContent || ''));
  const rowText = await page.evaluate(() => {
    const rows = Array.from(document.querySelectorAll('.el-table__body tr'));
    const tr = rows.find((r) => (r.textContent || '').includes('全链路测试站'));
    return tr ? tr.textContent.replace(/\s+/g, ' ').slice(0, 200) : null;
  });
  console.log('S1_row>>>', rowText);
  await page.screenshot({ path: 'logs/r92-s1-list-unconfigured.png' });

  // S2: 打开定价抽屉——验证横幅与空表单
  await page.evaluate(() => {
    const rows = Array.from(document.querySelectorAll('.el-table__body tr'));
    const tr = rows.find((r) => (r.textContent || '').includes('全链路测试站'));
    const btn = Array.from(tr.querySelectorAll('button')).find((b) => b.textContent.includes('充电定价'));
    btn.click();
  });
  await page.waitForTimeout(1200);
  const drawer = await page.evaluate(() => {
    const d = Array.from(document.querySelectorAll('.el-drawer')).find((x) => (x.textContent || '').includes('充电定价'));
    if (!d) return null;
    const banner = d.querySelector('.el-alert__title');
    const nums = Array.from(d.querySelectorAll('.el-input-number input'));
    return {
      bannerText: banner ? banner.textContent : null,
      inputCount: nums.length,
      inputValues: nums.map((i) => i.value)
    };
  });
  console.log('S2_drawer>>>', JSON.stringify(drawer));
  await page.screenshot({ path: 'logs/r92-s2-drawer-empty.png' });

  // S3: 空表单直接保存 → 校验提示
  await page.evaluate(() => {
    const d = Array.from(document.querySelectorAll('.el-drawer')).find((x) => (x.textContent || '').includes('充电定价'));
    const btn = Array.from(d.querySelectorAll('button')).find((b) => /保\s*存|确定|提交/.test(b.textContent));
    btn.click();
  });
  await page.waitForTimeout(800);
  console.log('S3_empty_save_msg>>>', await lastMessage(page));
  const drawerStillOpen = await page.evaluate(() =>
    !!Array.from(document.querySelectorAll('.el-drawer')).find((x) => (x.textContent || '').includes('充电定价')));
  console.log('S3_drawer_still_open>>>', drawerStillOpen);

  // S4: 填写 1.2345 / 0.5 保存
  const inputs = page.locator('.el-drawer .el-input-number input');
  await inputs.nth(0).fill('1.2345');
  await inputs.nth(1).fill('0.5');
  await page.evaluate(() => {
    const d = Array.from(document.querySelectorAll('.el-drawer')).find((x) => (x.textContent || '').includes('充电定价'));
    const btn = Array.from(d.querySelectorAll('button')).find((b) => /保\s*存|确定|提交/.test(b.textContent));
    btn.click();
  });
  await page.waitForTimeout(1500);
  console.log('S4_save_msg>>>', await lastMessage(page));
  await page.waitForTimeout(1500);
  const drawerClosed = await page.evaluate(() =>
    !Array.from(document.querySelectorAll('.el-drawer')).find((x) => (x.textContent || '').includes('充电定价')));
  console.log('S4_drawer_closed>>>', drawerClosed);

  // S5: 列表刷新——定价列应显示单价与生效日
  await page.waitForTimeout(1000);
  const rowText2 = await page.evaluate(() => {
    const rows = Array.from(document.querySelectorAll('.el-table__body tr'));
    const tr = rows.find((r) => (r.textContent || '').includes('全链路测试站'));
    return tr ? tr.textContent.replace(/\s+/g, ' ').slice(0, 220) : null;
  });
  console.log('S5_row_after_save>>>', rowText2);
  await page.screenshot({ path: 'logs/r92-s5-list-configured.png' });

  // S6: 重开抽屉——回显 1.2345/0.5，无「未配置」横幅
  await page.evaluate(() => {
    const rows = Array.from(document.querySelectorAll('.el-table__body tr'));
    const tr = rows.find((r) => (r.textContent || '').includes('全链路测试站'));
    const btn = Array.from(tr.querySelectorAll('button')).find((b) => b.textContent.includes('充电定价'));
    btn.click();
  });
  await page.waitForTimeout(1200);
  const drawer2 = await page.evaluate(() => {
    const d = Array.from(document.querySelectorAll('.el-drawer')).find((x) => (x.textContent || '').includes('充电定价'));
    if (!d) return null;
    const banner = d.querySelector('.el-alert__title');
    const nums = Array.from(d.querySelectorAll('.el-input-number input'));
    return { bannerText: banner ? banner.textContent : null, inputValues: nums.map((i) => i.value) };
  });
  console.log('S6_drawer_reopen>>>', JSON.stringify(drawer2));
  await page.screenshot({ path: 'logs/r92-s6-drawer-reopen.png' });

  await browser.close();
})();
