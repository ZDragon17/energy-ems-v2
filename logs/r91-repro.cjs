// R91: 告警中心超管「全部租户」下钻后批量恢复跨租户行为
// 场景：全部租户勾选 → 下钻租户3勾选 → 切回全部租户 → 选择态是否残留并误提交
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

const barText = (page) => page.evaluate(() => {
  const bar = document.querySelector('.batch-bar');
  if (!bar) return null;
  const count = bar.querySelector('.batch-count');
  return { visible: !!(bar.offsetWidth || bar.offsetHeight), count: count ? count.textContent.trim() : '' };
});

const checkRowByMessage = (page, marker) => page.evaluate((m) => {
  const rows = Array.from(document.querySelectorAll('.el-table__body-wrapper tr'));
  let hit = 0;
  for (const tr of rows) {
    if (!(tr.textContent || '').includes(m)) continue;
    const cb = tr.querySelector('.el-checkbox');
    if (cb && !cb.classList.contains('is-disabled')) {
      const input = cb.querySelector('input');
      if (input) { input.click(); } else { cb.click(); }
      hit++;
    }
  }
  return hit;
}, marker);

const tableHas = (page, marker) => page.evaluate((m) => (document.body.textContent || '').includes(m), marker);

const lastMessage = (page) => page.evaluate(() =>
  Array.from(document.querySelectorAll('.el-message')).map((n) => n.textContent.trim()).join('|'));

(async () => {
  const browser = await chromium.launch({ executablePath: CHROME });
  const page = await browser.newPage();
  await login(page);
  await page.goto('http://localhost:5173/alert/center', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2000);

  // S1: 全部租户（未下钻）——勾选本租户 2 条测试告警
  console.log('S1_rows_t1>>>', await tableHas(page, 'R91TEST-T1-A'), '| t3>>>', await tableHas(page, 'R91TEST-T3-A'));
  console.log('S1_check_t1>>>', await checkRowByMessage(page, 'R91TEST-T1'));
  await page.waitForTimeout(400);
  console.log('S1_bar>>>', JSON.stringify(await barText(page)));
  await page.screenshot({ path: 'logs/r91-s1-alltenants-selected.png' });

  // S2: 下钻租户3（选「调通测试A」）
  await page.locator('.el-select').first().click();
  await page.waitForTimeout(600);
  await page.locator('.el-select-dropdown__item', { hasText: '调通测试A' }).first().click();
  await page.waitForTimeout(1800);
  console.log('S2_rows_t3>>>', await tableHas(page, 'R91TEST-T3-A'), '| t1_gone>>>', !(await tableHas(page, 'R91TEST-T1-A')));
  console.log('S2_bar_after_drill>>>', JSON.stringify(await barText(page)));
  console.log('S2_check_t3>>>', await checkRowByMessage(page, 'R91TEST-T3'));
  await page.waitForTimeout(400);
  console.log('S2_bar_after_t3select>>>', JSON.stringify(await barText(page)));
  await page.screenshot({ path: 'logs/r91-s2-drilled-selected.png' });

  // S3: 切回全部租户（hover 出清除按钮并点击）
  const sel = page.locator('.el-select').first();
  await sel.hover();
  await page.waitForTimeout(400);
  const clearBtn = sel.locator('.el-select__clear');
  if (await clearBtn.count()) { await clearBtn.click(); console.log('S3_clear_clicked>>> true'); }
  else { console.log('S3_clear_clicked>>> false (no clear icon)'); }
  await page.waitForTimeout(1800);
  console.log('S3_rows_t1>>>', await tableHas(page, 'R91TEST-T1-A'));
  console.log('S3_bar_back_alltenants>>>', JSON.stringify(await barText(page)));
  await page.screenshot({ path: 'logs/r91-s3-back-alltenants.png' });

  // S4: 若批量条复活且含陈旧选择 → 提交并观察提示
  const bar = await barText(page);
  if (bar && bar.visible) {
    await page.locator('.batch-bar button', { hasText: '批量恢复' }).click();
    await page.waitForTimeout(700);
    console.log('S4_confirm_dialog>>>', await page.evaluate(() => {
      const m = document.querySelector('.el-message-box');
      return m ? m.textContent : null;
    }));
    await page.screenshot({ path: 'logs/r91-s4-confirm.png' });
    const confirmBtn = page.locator('.el-message-box__btns button', { hasText: '恢复' });
    if (await confirmBtn.count()) {
      await confirmBtn.click();
      await page.waitForTimeout(1500);
      console.log('S4_result_message>>>', await lastMessage(page));
      await page.screenshot({ path: 'logs/r91-s4-after-submit.png' });
    }
  } else {
    console.log('S4_skipped: batch bar hidden after switching back');
  }

  // S5: 正向对照——重新勾选本租户 2 条，批量恢复
  console.log('S5_check_t1>>>', await checkRowByMessage(page, 'R91TEST-T1'));
  await page.waitForTimeout(400);
  console.log('S5_bar>>>', JSON.stringify(await barText(page)));
  if ((await barText(page))?.visible) {
    await page.locator('.batch-bar button', { hasText: '批量恢复' }).click();
    await page.waitForTimeout(700);
    await page.locator('.el-message-box__btns button', { hasText: '恢复' }).click();
    await page.waitForTimeout(1500);
    console.log('S5_result_message>>>', await lastMessage(page));
    await page.screenshot({ path: 'logs/r91-s5-positive-recover.png' });
  }

  await browser.close();
})();
