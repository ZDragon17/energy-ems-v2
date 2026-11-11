/**
 * R165 API 层：租户开通全流程 + 停用登录闸门
 * S1 POST /api/tenants 建租户（含白标+一个付费模块）
 * S2 GET /api/tenants 列表包含新租户
 * S3 新租户 admin 登录 ✓
 * S4 PUT status=0 → 新租户 admin 登录被拒
 * S5 PUT status=1 → 登录恢复
 * S6 白标 PUT → GET 回显
 */
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'
const H = (tk) => ({ Authorization: 'Bearer ' + tk, 'Content-Type': 'application/json' })

;(async () => {
  // admin 登录
  const lg = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: H(undefined),
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  })).json()
  const tk = lg.data?.token
  console.log('S0 admin 登录:', lg.code === 0 ? 'ok' : JSON.stringify(lg))

  const uname = 'r165t' + (Date.now() % 100000)
  const pwd = 'Tenant!2345'
  // S1 建租户
  const cr = await (await fetch(API + '/tenants', {
    method: 'POST', headers: H(tk),
    body: JSON.stringify({
      name: uname, contact: 'R165联系人', phone: '13800000000',
      username: uname, nickname: 'R165租户管理员', password: pwd,
      modules: ['evcs'], expiry: '2027-01-01',
      whiteLabel: { systemName: uname + '白标名', logoUrl: '/logo.png' }
    })
  })).json()
  const tid = cr.data
  console.log('S1 建租户:', cr.code === 0 ? `ok id=${tid}` : JSON.stringify(cr))
  if (!tid) throw new Error('建租户失败')

  // S2 列表包含
  const lst = await (await fetch(API + '/tenants', { headers: H(tk) })).json()
  const found = Array.isArray(lst) ? lst.find((t) => t.id === tid) : (lst?.data || []).find((t) => t.id === tid)
  console.log('S2 列表含新租户:', found ? `ok（${found.name} / 模块 ${found.moduleCount} / 白标 ${found.whiteLabelName}）` : '✗')

  // S3 新租户 admin 登录
  const lg2 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: H(undefined),
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S3 新租户登录:', lg2.code === 0 ? 'ok' : JSON.stringify(lg2))

  // S4 停用 → 登录被拒
  const d1 = await (await fetch(API + '/tenants/' + tid, { method: 'PUT', headers: H(tk), body: JSON.stringify({ status: 0 }) })).json()
  const lg3 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: H(undefined),
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S4 停用后登录:', lg3.code === 0 ? '✗ 未被拒！' : `被拒「${lg3.message}」✓`)

  // S5 启用 → 登录恢复
  const d2 = await (await fetch(API + '/tenants/' + tid, { method: 'PUT', headers: H(tk), body: JSON.stringify({ status: 1 }) })).json()
  const lg4 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: H(undefined),
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S5 启用后登录:', lg4.code === 0 ? 'ok ✓' : JSON.stringify(lg4))

  // S6 白标配置
  const wlP = await (await fetch(API + '/tenants/' + tid + '/white-label', {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ systemName: uname + '新白标', logoUrl: 'https://example.com/logo.png', loginBgUrl: '', faviconUrl: '' })
  })).json()
  const wlG = await (await fetch(API + '/tenants/' + tid + '/white-label', { headers: H(tk) })).json()
  const wlData = wlG.data || wlG
  console.log('S6 白标配置:', wlP.code === 0 ? `保存 ok / 回显「${wlData.systemName}」「${wlData.logoUrl}」` : JSON.stringify(wlP))

  // 清理：租户无删除端点（TenantController 无 DELETE），停用 + 标记
  console.log('\n清理：租户无 DELETE 端点，停用残留测试租户 id=' + tid + '（name=' + uname + '，admin=' + uname + '）')
  const d3 = await (await fetch(API + '/tenants/' + tid, { method: 'PUT', headers: H(tk), body: JSON.stringify({ status: 0 }) })).json()
  console.log('最终停用:', d3.code === 0 ? 'ok' : JSON.stringify(d3))
  console.log('DONE')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
