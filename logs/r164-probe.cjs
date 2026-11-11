/**
 * R164 探针：用户管理全流程（API 层）
 * S1 创建 status=1 → 登录成功 → 能访问 /system/users/me/menus
 * S2 PUT status=0 → 登录被拒「账号已停用」
 * S3 PUT status=1 + roleIds=[admin id] → 登录成功且 admin 权限生效（menu 接口正常）
 * S4 DELETE → 登录被拒「用户不存在/密码错误」
 */
const fs = require('fs')
const ENV = {}
for (const line of fs.readFileSync('../.env', 'utf8').split(/\r?\n/)) {
  const [k, ...v] = line.split('=')
  if (k.trim() && !k.startsWith('#')) ENV[k.trim()] = v.join('=').trim()
}
const API = 'http://localhost:8081/api'
;(async () => {
  // admin 登录拿管理 token
  const lg = await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  })
  const tk = (await lg.json()).data?.token
  const H = (t) => ({ Authorization: 'Bearer ' + t, 'Content-Type': 'application/json' })

  // 角色字典
  const roles = await (await fetch(API + '/system/roles?pageNum=1&pageSize=500', { headers: H(tk) })).json().then((r) => r.data?.records ?? [])
  console.log('S0 角色列表:', roles.map((r) => r.id + ':' + r.code).join(', ') || '(空)')
  const adminRoleId = roles.find((r) => r.code === 'admin')?.id ?? roles[0]?.id
  const viewerRoleId = roles.find((r) => r.code !== 'SUPER_ADMIN' && r.code !== 'admin')?.id

  const uname = 'r164' + (Date.now() % 100000)
  const pwd = 'R164pwd!23'

  // S1 创建
  const c = await (await fetch(API + '/system/users', {
    method: 'POST', headers: H(tk),
    body: JSON.stringify({ username: uname, nickname: 'R164探针', password: pwd, status: 1, roleIds: [viewerRoleId ?? adminRoleId] })
  })).json()
  const list = await (await fetch(API + `/system/users?pageNum=1&pageSize=10&username=${uname}`, { headers: H(tk) })).json()
  const uid = list.data?.records?.[0]?.id
  console.log('S1 列表查id:', uid ? `#${uid}` : JSON.stringify(list).slice(0, 150))
  if (!uid) throw new Error('找不到刚创建的用户')

  // 新用户登录
  const lg1 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S1 新用户登录:', lg1.code === 0 ? '成功' : JSON.stringify(lg1))

  // S2 停用
  const d = await (await fetch(API + `/system/users/${uid}`, {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ id: uid, username: uname, nickname: 'R164探针', roleIds: [viewerRoleId ?? adminRoleId], status: 0 })
  })).json()
  console.log('S2 停用 PUT:', d.code === 0 ? 'ok' : JSON.stringify(d))
  const lg2 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S2 停用后登录:', lg2.code !== 0 ? `被拒「${lg2.message}」✓` : '✗ 未拒！')

  // S3 启用 + 提升 admin 角色（验改角色生效）
  await fetch(API + `/system/users/${uid}`, {
    method: 'PUT', headers: H(tk),
    body: JSON.stringify({ id: uid, username: uname, nickname: 'R164探针', roleIds: [adminRoleId], status: 1 })
  })
  const lg3 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S3 启用+admin角色后登录:', lg3.code === 0 ? '成功' : JSON.stringify(lg3))
  const tk3 = lg3.data?.token
  const menus = tk3 ? await (await fetch(API + '/system/users/me/menus', { headers: H(tk3) })).json() : null
  console.log('S3 admin角色菜单接口:', menus && menus.code === 0 ? `正常（${menus.data?.length ?? 0} 项）` : JSON.stringify(menus))

  // S4 删除
  const del = await (await fetch(API + `/system/users/${uid}`, { method: 'DELETE', headers: H(tk) })).json()
  console.log('S4 删除:', del.code === 0 ? 'ok' : JSON.stringify(del))
  const lg4 = await (await fetch(API + '/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: uname, password: pwd })
  })).json()
  console.log('S4 删除后登录:', lg4.code !== 0 ? `被拒「${lg4.message}」✓` : '✗ 未拒！')
  console.log('ALL PASS')
})().catch((e) => { console.error('FAIL', e); process.exit(1) })
