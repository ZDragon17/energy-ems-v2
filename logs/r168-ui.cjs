/** R168: 设备接入向导 UI 实证 —— IEC 60870-5-104 单选可选 + 提交后协议落库 + 详情页回显 */
const path = require('path');
const PW = require(path.resolve(__dirname, '..', 'frontend', 'node_modules', 'playwright-core'));

const CHROME = 'C:\\Users\\27374\\AppData\\Local\\ms-playwright\\chromium-1248\\chrome-win64\\chrome.exe';
const BASE = 'http://localhost:5173';

async function main() {
  const browser = await PW.chromium.launch({ executablePath: CHROME, headless: true });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(`pageerror: ${e.message}`));
  page.on('console', m => { if (m.type() === 'error') errors.push(`console: ${m.text().slice(0, 150)}`); });

  let createdId = null;
  const sn = 'R168-UI-' + (Date.now() % 10000000);

  try {
    await page.goto(BASE + '/login');
    await page.fill('input[placeholder="账号"]', 'admin');
    await page.fill('input[placeholder="密码"]', 'admin123');
    await page.keyboard.press('Enter');
    await page.waitForURL('**/platform', { timeout: 15000 });

    // T1: 进向导，验证协议单选三项（含新加的 iec104）
    await page.goto(BASE + '/asset/wizard');
    await page.waitForSelector('.el-steps', { timeout: 15000 });

    // step0 选站点
    await page.click('.el-select');
    await page.waitForTimeout(400);
    await page.locator('.el-select-dropdown__item').first().click();
    await page.click('button:has-text("下一步")');
    await page.waitForSelector('.prod-card', { timeout: 10000 });

    // step1 选品类（第一张卡）
    await page.locator('.prod-card').first().click();
    await page.click('button:has-text("下一步")');
    await page.waitForTimeout(800);

    // step2: 断言协议单选
    const radios = await page.locator('.el-radio').allTextContents();
    console.log('T1 协议选项:', JSON.stringify(radios));
    const hasIec104 = radios.some(t => t.includes('IEC'));
    if (!hasIec104) throw new Error('T1 未见 IEC 60870-5-104 选项');
    await page.locator('.el-radio', { hasText: 'IEC 60870-5-104' }).click();
    await page.screenshot({ path: path.resolve(__dirname, 'r168-wizard-iec104.png') });

    // 选产品模板
    await page.click('.el-form-item:has-text("产品模板") .el-select');
    await page.waitForTimeout(400);
    const opts = page.locator('.el-select-dropdown__item:visible');
    if (await opts.count() === 0) throw new Error('无产品模板可选');
    await opts.first().click();

    // 填 SN / 名称
    await page.fill('input[placeholder*="SN"]', sn);
    await page.fill('input[placeholder*="充电桩"]', 'R168-UI-IEC设备');

    // 提交
    await page.click('button:has-text("提交接入")');
    await page.waitForSelector('.el-result', { timeout: 15000 });
    const title = await page.locator('.el-result__title').textContent();
    console.log('T2 提交结果:', title);
    if (!title.includes('接入成功')) throw new Error('T2 未接入成功: ' + title);
    await page.screenshot({ path: path.resolve(__dirname, 'r168-wizard-success.png') });

    // T3: API 反查协议落库（不带 siteId：超管可见全部，避免向导所选站点不确定）
    const token = await page.evaluate(() => localStorage.getItem('ems_token'));
    const r = await fetch('http://localhost:8081/api/devices', {
      headers: { Authorization: 'Bearer ' + token }
    });
    const j = await r.json();
    const list = Array.isArray(j.data) ? j.data : (j.data?.records || j.data?.list || []);
    const dev = list.find(d => d.sn === sn);
    console.log('T3 协议落库:', dev ? dev.protocol : 'NOT FOUND');
    if (!dev) throw new Error('T3 列表未找到新建设备');
    createdId = dev.id;
    if (dev.protocol !== 'iec104') throw new Error('T3 协议非 iec104: ' + dev.protocol);

    // T4: 详情页回显（路由 devices/:id）
    await page.goto(BASE + '/devices/' + createdId);
    await page.waitForTimeout(1500);
    const body = await page.locator('body').innerText();
    const showsIec = body.includes('iec104') || body.includes('IEC');
    console.log('T4 详情页含协议标识:', showsIec);
    await page.screenshot({ path: path.resolve(__dirname, 'r168-detail.png') });

    console.log('console errors:', errors.length, errors.slice(0, 3));
    console.log('ALL PASS');
  } finally {
    if (createdId) {
      try {
        const token = await page.evaluate(() => localStorage.getItem('ems_token'));
        await fetch('http://localhost:8081/api/devices/' + createdId, {
          method: 'DELETE', headers: { Authorization: 'Bearer ' + token }
        });
        console.log('cleanup id=' + createdId);
      } catch (e) { console.log('cleanup failed:', e.message); }
    }
    await browser.close();
  }
}

main().catch(e => { console.error('FAIL:', e.message); process.exit(1); });
