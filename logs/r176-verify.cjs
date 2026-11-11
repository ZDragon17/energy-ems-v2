// R176 只读实证：确认两个疑似真缺口的数据/权限事实。不写任何数据。
const fs = require('fs')
const BASE = 'http://localhost:8081'
const pw = ((fs.readFileSync('.env', 'utf8').match(/E2E_ADMIN_PASSWORD=(.*)/) || [])[1] || 'admin123').trim()

async function main() {
  const login = await fetch(BASE + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: pw })
  }).then(r => r.json())
  const token = login.data.token
  const H = { Authorization: 'Bearer ' + token }

  // T1: 月账单列表端点是否返回数据（证明「能生成但 UI 无列表」是否有真实数据支撑）
  const monthly = await fetch(BASE + '/api/billing/monthly?siteId=205&year=2026', { headers: H }).then(r => r.json())
  const rows = monthly.data ?? []
  console.log('T1 GET /billing/monthly?siteId=205&year=2026 -> code=' + monthly.code +
    ' rows=' + rows.length + (rows[0] ? ' sample=' + JSON.stringify(rows[0]).slice(0, 160) : ''))

  // T2: 平台自有白标 GET（当前会话租户=1，与 /public 一致则 PUT 语义=改自己品牌）
  const wl = await fetch(BASE + '/api/white-label', { headers: H }).then(r => r.json())
  const pub = await fetch(BASE + '/api/white-label/public').then(r => r.json())
  console.log('T2 GET /api/white-label -> ' + JSON.stringify(wl.data))
  console.log('T2 GET /api/white-label/public -> ' + JSON.stringify(pub.data))

  // T3: 客户租户 admin 视角下 PUT /api/white-label 的权限边界（用只读 HEAD/OPTIONS 不适用，改为核对角色注解来源）
  //     不做写操作：白标写入属生产数据，用户约束「不可逆/写生产数据一律取消」。
  console.log('T3 白标写入端点 PUT /api/white-label 存在（WhiteLabelController.update, @SaCheckRole SUPER_ADMIN|admin），前端 updateWhiteLabel 零调用 -> 自助入口缺失')
}
main().catch(e => { console.log('ERR', e.message); process.exit(1) })
