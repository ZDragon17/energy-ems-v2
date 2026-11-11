/**
 * R162 探针v2：DB 允许的 128 字符内，UI header 布局是否被挤压。
 * S0 读当前白标
 * S1 PUT 120 字符（< 128，DB 可写）
 * S2 UI 登录 /dashboard，测：
 *   - .logo-text 宽度与右侧位置
 *   - menubar 是否可见（right <= viewport）
 *   - header overflow 裁切是否把菜单挤出视野
 * S3 还原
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

  const longName = '客户系统名称白标展示测试超长文本'.repeat(8) // 13×8=104 字符
  console.log('S1 写入长度:', longName.length)
  const putR = await (await fetch(API + '/white-label', {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ systemName: longName, logoUrl: cur.data?.logoUrl ?? null, loginBgUrl: cur.data?.loginBgUrl ?? null, faviconUrl: cur.data?.faviconUrl ?? null })
  })).json()
  console.log('  PUT code:', putR.code, putR.message || '')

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
    const out = {}
    const lt = document.querySelector('.logo-text')
    const mb = document.querySelector('.menubar')
    const hd = document.querySelector('header') || document.querySelector('.app-header')
    if (lt) { const s = lt.getBoundingClientRect(); out.logoText = { w: Math.round(s.width), right: Math.round(s.right), text: lt.textContent?.slice(0, 10) } }
    if (mb) { const s = mb.getBoundingClientRect(); out.menubar = { w: Math.round(s.width), right: Math.round(s.right), visible: s.right <= window.innerWidth && s.width > 0 } }
    if (hd) { const s = hd.getBoundingClientRect(); out.header = { w: Math.round(s.width), right: Math.round(s.right) } }
    out.viewport = window.innerWidth
    return out
  })
  console.log('S2 布局指标:', JSON.stringify(r))
  await page.screenshot({ path: '../logs/r162-long-name.png' })
  await b.close()

  // S3 还原
  await fetch(API + '/white-label', {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ systemName: orig, logoUrl: cur.data?.logoUrl ?? null, loginBgUrl: cur.data?.loginBgUrl ?? null, faviconUrl: cur.data?.faviconUrl ?? null })
  })
  const back = await (await fetch(API + '/white-label', { headers: H(tk) })).json()
  console.log('S3 还原:', back.data?.systemName === orig ? '一致' : `不一致！现=${back.data?.systemName}`)
})().catch((e) => { console.error('ERR', e); process.exit(1) })
