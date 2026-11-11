/** R167 操作日志页 API 实证：分页 + 筛选 + 脱敏 + 租户隔离 */
const BASE = 'http://localhost:8081/api';

async function login() {
  const r = await fetch(BASE + '/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      username: 'admin',
      password: process.env.E2E_ADMIN_PASSWORD || 'admin123'
    })
  });
  const j = await r.json();
  return j.data.token;
}

async function main() {
  const token = await login();
  const h = { 'Authorization': 'Bearer ' + token };

  // T1: 分页
  const r1 = await fetch(BASE + '/operation-logs?page=1&size=10', { headers: h });
  const j1 = await r1.json();
  console.log('T1 分页 code:', j1.code, 'records:', (j1.data?.records || []).length, 'total:', j1.data?.total);

  // T2: username 模糊
  const r2 = await fetch(BASE + '/operation-logs?page=1&size=10&username=admin', { headers: h });
  const j2 = await r2.json();
  const usernames = (j2.data?.records || []).map(r => r.username);
  console.log('T2 username=admin records:', (j2.data?.records || []).length, '样本:', usernames.slice(0, 3).join(','));

  // T3: module 精确
  const r3 = await fetch(BASE + '/operation-logs?page=1&size=10&module=user', { headers: h });
  const j3 = await r3.json();
  console.log('T3 module=user records:', (j3.data?.records || []).length, 'modules:', [...new Set((j3.data?.records || []).map(r => r.module))].join(','));

  // T4: 脱敏检查——找含 password 的入参记录
  const r4 = await fetch(BASE + '/operation-logs?page=1&size=50', { headers: h });
  const j4 = await r4.json();
  let masked = 0, unmasked = 0;
  for (const rec of j4.data?.records || []) {
    if (rec.params && (rec.params.includes('password') || rec.params.includes('"code"'))) {
      if (rec.params.includes('******')) masked++;
      else if (rec.params.includes('change-me') || rec.params.includes('admin123')) unmasked++;
    }
  }
  console.log('T4 脱敏检查：含密码字段记录数', masked + unmasked, '已脱敏', masked, '未脱敏', unmasked);

  // T5: 超管全量 vs 租户隔离
  const r5 = await fetch(BASE + '/operation-logs?page=1&size=5', { headers: h });
  const j5 = await r5.json();
  const tenants = [...new Set((j5.data?.records || []).map(r => r.tenantId))];
  console.log('T5 超管租户分布:', tenants.join(',') || '(无 tenantId 字段)');

  console.log('\nR167 API 实证完成');
}

main().catch(e => { console.error('FAIL:', e.message); process.exit(1); });
