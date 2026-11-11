/**
 * R162 验证：@Size(max=128) 生效 + UI 截断生效
 * S1: PUT 450 字符 → 期望 400「系统名称不能超过 128 字符」（非 DB 500）
 * S2: PUT 128 字符 → 期望 code 0（成功）
 * S3: UI .logo-text 宽度 <= 200px（ellipsis 生效）
 * S4: 还原
 */
const { chromium } = require(require('path').resolve(process.cwd(), 'node_modules/playwright-core'))
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'
;(async () => {
  const H = (t) => ({ Authorization: 'Bearer ' + t, 'Content-Type': 'application/json' })
  const lg = await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  })
  const tk = (await lg.json()).data?.token
  const cur = await (await fetch(API + '/white-label', { headers: H(tk) })).json()
  const orig = cur.data?.systemName
  console.log('S0 原 systemName:', String(orig))

  // S1: 450 字符 → 期望 400
  const big = '超'.repeat(450)
  const r1 = await (await fetch(API + '/white-label', {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ systemName: big, logoUrl: cur.data?.logoUrl ?? null, loginBgUrl: cur.data?.loginBgUrl ?? null, faviconUrl: cur.data?.faviconUrl ?? null })
  })).json()
  console.log('S1 450字符 PUT code:', r1.code, '| msg:', r1.message)
  if (r1.code !== 400 || !String(r1.message || '').includes('128')) throw new Error('S1 失败：@Size 未生效或错误码不符')

  // S2: 128 字符 → 期望 0
  const ok = '客户系统名称白标展示测试超长文本'.repeat(8) // 128
  const r2 = await (await fetch(API + '/white-label', {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ systemName: ok, logoUrl: cur.data?.logoUrl ?? null, loginBgUrl: cur.data?.loginBgUrl ?? null, faviconUrl: cur.data?.faviconUrl ?? null })
  })).json()
  console.log('S2 128字符 PUT code:', r2.code)
  if (r2.code !== 0) throw new Error('S2 失败：128 应写入成功')

  // S3: UI 截断
  const b = await chromium.launch({
    executablePath: 'C:/Users/27374/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe',
    headless: true
  })
  const page = await b.newPage({ viewport: { width: 1440, height: 900 } })
  await page.goto('http://localhost:5173/login')
  await page.fill('input[placeholder="账号"]', 'admin')
  await page.fill('input[placeholder="密码"]', ENV.E2E_ADMIN_PASSWORD)
  await page.click('button:has-text("登 录")')
  await page.waitForURL((u) => !String(u).includes('/login'), { timeout: 10_000 })
  await page.goto('http://localhost:5173/dashboard')
  await page.waitForTimeout(2500)
  const r = await page.evaluate(() => {
    const lt = document.querySelector('.logo-text')
    if (!lt) return null
    const s = lt.getBoundingClientRect()
    return { w: Math.round(s.width), scrollW: lt.scrollWidth, text: lt.textContent?.slice(0, 8) }
  })
  console.log('S3 logoText:', JSON.stringify(r))
  if (!r || r.w > 200) throw new Error('S3 失败：截断未生效，宽 ' + (r && r.w))
  await page.screenshot({ path: '../logs/r162-truncated.png' })
  await b.close()

  // S4: 还原
  await fetch(API + '/white-label', {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ systemName: orig, logoUrl: cur.data?.logoUrl ?? null, loginBgUrl: cur.data?.loginBgUrl ?? null, faviconUrl: cur.data?.faviconUrl ?? null })
  })
  const back = await (await fetch(API + '/white-label', { headers: H(tk) })).json()
  console.log('S4 还原:', back.data?.systemName === orig ? '一致' : `不一致！现=${back.data?.systemName}`)
  console.log('ALL PASS')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
