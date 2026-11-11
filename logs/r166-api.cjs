/**
 * R166 API 层：角色菜单权限分配链路
 * S1 GET /api/system/menus 菜单树（确认树结构存在）
 * S2 创建临时角色（code=r166role, name=R166角色）
 * S3 GET /api/system/roles/{id}/menus 初始空
 * S4 POST /api/system/roles/{id}/menus 分配部分菜单（叶子节点）
 * S5 GET 回显验证
 * S6 DELETE 清理角色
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
  const tk = lg.data.token
  console.log('S0 admin 登录:', lg.code === 0 ? 'ok' : JSON.stringify(lg))

  // S1 菜单树
  const menus = await (await fetch(API + '/system/menus', { headers: H(tk) })).json()
  const menuArr = Array.isArray(menus) ? menus : menus.data
  console.log('S1 菜单树根节点数:', menuArr?.length, '(顶层目录/菜单)')
  if (menuArr?.length) {
    const first = menuArr[0]
    console.log('  首节点:', first.name, 'type=', first.type, 'children=', first.children?.length)
  }

  // S2 创建角色
  const code = 'r166role' + (Date.now() % 10000)
  const cr = await (await fetch(API + '/system/roles', {
    method: 'POST', headers: H(tk),
    body: JSON.stringify({ code, name: 'R166角色', remark: 'R166 测试角色' })
  })).json()
  // create 返回 Result<Void> 无 id → 列表反查
  const lst = await (await fetch(API + '/system/roles?pageNum=1&pageSize=100&code=' + code, { headers: H(tk) })).json()
  const larr = Array.isArray(lst) ? lst : lst.data?.records
  const rid = larr?.find((r) => r.code === code)?.id
  console.log('S2 建角色:', cr.code === 0 ? 'ok' : JSON.stringify(cr), '列表反查 id=', rid)
  if (!rid) throw new Error('找不到刚建的角色')
  const mg = await (await fetch(API + '/system/roles/' + rid + '/menus', { headers: H(tk) })).json()
  const menuArr2 = Array.isArray(mg) ? mg : mg.data
  console.log('S3 初始菜单数:', menuArr2?.length, '(期望空)')

  // S4 分配菜单：取顶层第一个节点的所有叶子
  if (menuArr?.length) {
    const node = menuArr[0]
    const leafIds = []
    function collect(n) {
      if (n.children?.length) n.children.forEach(collect)
      else leafIds.push(n.id)
    }
    collect(node)
    console.log('S4 分配叶子数:', leafIds.length, '（前 5 个:', leafIds.slice(0, 5))
    const assign = await (await fetch(API + '/system/roles/' + rid + '/menus', {
      method: 'POST', headers: H(tk),
      body: JSON.stringify({ menuIds: leafIds })
    })).json()
    console.log('S4 分配结果:', assign.code === 0 ? 'ok' : JSON.stringify(assign))

    // S5 回显
    const mg2 = await (await fetch(API + '/system/roles/' + rid + '/menus', { headers: H(tk) })).json()
    const menuArr3 = Array.isArray(mg2) ? mg2 : mg2.data
    console.log('S5 回显菜单数:', menuArr3?.length, '(期望', leafIds.length + ')')
    const same = menuArr3?.length === leafIds.length
    console.log('S5 数量一致:', same ? '✓' : '✗')
  }

  // S6 清理
  const del = await (await fetch(API + '/system/roles/' + rid, { method: 'DELETE', headers: H(tk) })).json()
  console.log('S6 清理删除角色:', del.code === 0 ? 'ok' : JSON.stringify(del))
  console.log('DONE')
})().catch((e) => { console.error('FAIL', e.message); process.exit(1) })
