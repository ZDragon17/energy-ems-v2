/**
 * R172 验证：设备 API-Key 端点跨租户越权的异常码从 500（BusinessException 单参构造）
 * 收敛为 403，与全仓其它越权路径（SecurityException / BusinessException(403,..)）一致。
 *
 * 复现路径（沿用 R160）：admin 建一个 ops_viewer 用户（非 SUPER_ADMIN）→ 用该用户登录
 * → GET /api/device-auth/devices/{id}/keys → assertDeviceOwned → assertTenantOwns 抛异常。
 * 修复前：code=500「无权操作非本租户的设备 {id}」；修复后：code=403。
 *
 * 清理：finally 删除探针用户。
 */
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'

;(async () => {
  const login = async (u, p) => {
    const r = await fetch(API + '/auth/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: u, password: p })
    })
    const d = await r.json()
    if (d.code !== 0) throw new Error('login fail ' + JSON.stringify(d))
    return d.data.token
  }
  const H = (t) => ({ Authorization: 'Bearer ' + t, 'Content-Type': 'application/json' })
  const adminTk = await login('admin', ENV.E2E_ADMIN_PASSWORD)

  // 角色字典：挑一个非 SUPER_ADMIN / 非 admin 的普通角色
  const roles = await (await fetch(API + '/system/roles?pageNum=1&pageSize=500', { headers: H(adminTk) }))
    .json().then((r) => r.data?.records ?? [])
  const viewerRoleId = roles.find((r) => r.code !== 'SUPER_ADMIN' && r.code !== 'admin')?.id
  console.log('S0 角色:', roles.map((r) => `${r.id}:${r.code}`).join(', ') || '(空)', '| viewer=', viewerRoleId)

  // 取一台设备
  const devD = await (await fetch(API + '/devices?pageNum=1&pageSize=5', { headers: H(adminTk) })).json()
  const dev = (devD.data?.records || devD.data || [])[0]
  if (!dev) throw new Error('没有可用设备')
  console.log('S0 设备:', `#${dev.id} ${dev.name} site=${dev.siteId}`)

  const uname = 'r172' + (Date.now() % 100000)
  const pwd = 'R172pwd!23'
  const created = await (await fetch(API + '/system/users', {
    method: 'POST', headers: H(adminTk),
    body: JSON.stringify({ username: uname, nickname: 'R172探针', password: pwd, status: 1, roleIds: [viewerRoleId] })
  })).json()
  console.log('S1 建用户:', created.code === 0 ? '成功' : JSON.stringify(created).slice(0, 150))

  const list = await (await fetch(API + `/system/users?pageNum=1&pageSize=10&username=${uname}`, { headers: H(adminTk) })).json()
  const uid = list.data?.records?.[0]?.id
  console.log('S1 用户 id:', uid ? `#${uid}` : JSON.stringify(list).slice(0, 150))

  let ok = false
  try {
    const userTk = await login(uname, pwd)
    // 对照 1：设备详情（站点越权，SecurityException → 403）
    const d1 = await (await fetch(API + `/devices/${dev.id}`, { headers: H(userTk) })).json()
    console.log(`S2 GET /devices/${dev.id} -> code=${d1.code} msg=${d1.message || d1.msg || ''}`)
    // 对照 2：API-Key 列表（本轮修复目标）
    const d2 = await (await fetch(API + `/device-auth/devices/${dev.id}/keys`, { headers: H(userTk) })).json()
    console.log(`S2 GET /device-auth/devices/${dev.id}/keys -> code=${d2.code} msg=${d2.message || d2.msg || ''}`)
    // 对照 3：签发（@SaCheckRole 会先拦，记录但不作为本轮断言）
    const d3 = await (await fetch(API + `/device-auth/devices/${dev.id}/keys`, { method: 'POST', headers: H(userTk) })).json()
    console.log(`S2 POST /device-auth/devices/${dev.id}/keys -> code=${d3.code} msg=${d3.message || d3.msg || ''}`)

    if (d2.code !== 403) {
      throw new Error(`期望 keys 越权 code=403，实测 code=${d2.code}（${d2.message || d2.msg}）`)
    }
    if (d1.code !== 403) {
      throw new Error(`对照：设备详情越权应仍为 403，实测 ${d1.code}`)
    }
    console.log('PASS: keys 越权 403 与设备详情越权 403 口径一致（修复前 keys=500）')
    ok = true
  } finally {
    if (uid) {
      const del = await (await fetch(API + `/system/users/${uid}`, { method: 'DELETE', headers: H(adminTk) })).json()
      console.log('清理用户:', del.code === 0 ? '已删' : JSON.stringify(del).slice(0, 120))
    }
  }
  if (!ok) process.exit(1)
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
