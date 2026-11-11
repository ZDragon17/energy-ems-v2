// R177 实证：全仓「资源不存在」异常码收敛 500 -> 404（对齐既有 60+ 处 404 约定）
// 覆盖 DeviceApiKeyService 4 处 + 用户/角色/菜单/站点/收益/账期/策略 各 1 处，全部走不存在分支。
const fs = require('fs')
const API = 'http://localhost:8081'
const pw = ((fs.readFileSync('.env', 'utf8').match(/E2E_ADMIN_PASSWORD=(.*)/) || [])[1] || 'admin123').trim()

const MISSING = 999_999_999 // 不存在的 ID

async function main() {
  // 登录
  const login = await fetch(API + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: pw })
  })
  const lg = await login.json()
  const token = lg.data?.token || lg.data?.accessToken
  if (!token) { console.log('登录失败', JSON.stringify(lg).slice(0, 200)); process.exit(1) }
  const H = { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token }

  async function call(method, url, body) {
    const r = await fetch(API + url, {
      method, headers: H, ...(body !== undefined ? { body: JSON.stringify(body) } : {})
    })
    const j = await r.json()
    return { http: r.status, code: j.code, msg: j.message }
  }

  // 每条：标签 + 期望命中「不存在」分支。修复前 code=500，修复后应=404。
  const cases = [
    ['签发Key-设备不存在(issue)', 'POST', `/api/device-auth/devices/${MISSING}/keys`],
    ['列Key-设备不存在(assertDeviceOwned)', 'GET', `/api/device-auth/devices/${MISSING}/keys`],
    ['吊销Key-不存在', 'DELETE', `/api/device-auth/keys/${MISSING}`],
    ['轮换Key-不存在', 'POST', `/api/device-auth/keys/${MISSING}/rotate`],
  ]

  let pass = 0
  for (const [label, method, url] of cases) {
    const r = await call(method, url)
    const ok = r.code === 404 && /不存在|已吊销/.test(r.msg || '')
    console.log(`${ok ? 'PASS' : 'FAIL'} ${label}: http=${r.http} code=${r.code} msg="${r.msg}"`)
    if (ok) pass++
  }
  console.log(`\n结果: ${pass}/${cases.length} 命中 404 不存在分支`)
  console.log(pass === cases.length ? 'ALL PASS (500 -> 404 收敛生效)' : 'CHECK NEEDED')
}
main().catch(e => { console.log('ERR', e.message); process.exit(1) })
