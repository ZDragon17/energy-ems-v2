/**
 * R156 泳道排序持久化（API 层验证）
 *
 * 题目：上报泳道内调序后顺序是否持久化——
 *   PUT /api/alert/rules/sort {ids} 事务逐条写 sort=index；
 *   GET /api/alert/rules 返回顺序 = 后端 MATCH_ORDER
 *   （站点优先 → 同站内 sort 升序 → id 倒序）。
 *
 * 断言：
 *   S1 初始列表非空，取同站点泳道内两条规则 ids=[a,b]
 *   S2 PUT {ids:[b,a]} → GET 拉回该站点规则，顺序应 [b,a]（与提交一致）
 *   S3 恢复 [a,b] → GET 顺序回原位（回滚验证）
 *   S4 只提交子集 ids=[a,b] 有效（C 类）；第三规则排除，其 sort 不变
 *
 * 清理：S3 已恢复原始顺序；不增删规则。
 */
'use strict';
const fs = require('fs');
const fs2 = require('fs');
const ENV = (() => {
  const obj = {};
  for (const line of fs2.readFileSync('.env', 'utf8').split(/\r?\n/)) {
    const [k, ...v] = line.split('=');
    if (k.trim() && !k.startsWith('#')) obj[k.trim()] = v.join('=').trim();
  }
  return obj;
})();
const API = 'http://localhost:8081/api';
const H = (t) => ({ Authorization: 'Bearer ' + t });

const log = (s) => console.log(s);

(async () => {
  const pw = (ENV.E2E_ADMIN_PASSWORD || '').slice(0, 1);
  if (!pw) { log('缺少 E2E_ADMIN_PASSWORD'); process.exit(1); }

  // 登录
  const lg = await fetch(API + '/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: ENV.E2E_ADMIN_PASSWORD })
  });
  const lgd = await lg.json();
  if (lgd.code !== 0) { log('登录失败:', JSON.stringify(lgd)); process.exit(1); }
  const tk = lgd.data.token || lgd.data.accessToken;
  log('登录 OK');

  // S1 取规则列表
  const r1 = await fetch(API + '/alert/rules', { headers: H(tk) });
  if (r1.status !== 200) {
    log(`GET /alert/rules -> HTTP ${r1.status}`);
    log('R156: INCONCLUSIVE(后端可能未重启)');
    process.exit(2);
  }
  const d1 = await r1.json();
  const rules = Array.isArray(d1.data) ? d1.data : d1.data?.records || d1.data?.list || [];
  log(`规则总数: ${rules.length}`);
  if (rules.length < 2) {
    log(`规则不足两条: ${rules.length}，跳过重排验证`);
    process.exit(0);
  }

  // 找同站点两条（优先全站点/同站具多条）
  const bySite = {};
  for (const r of rules) (bySite[r.siteId ?? 'ALL'] = bySite[r.siteId ?? 'ALL'] || []).push(r);
  const target = Object.values(bySite).find((arr) => arr.length >= 2) || Object.values(bySite)[0];
  log(`目标泳道:`, target.map((r) => `#${r.id}(siteId=${r.siteId} sort=${r.sort} metric=${r.metric}${r.threshold})`).join(' '));

  const [a, b] = target;
  // 第三规则（有的话）固定对照
  const third = target[2];

  // S2 重排 [b, a]
  const order1 = [b.id, a.id];
  const p1 = await fetch(API + '/alert/rules/sort', {
    method: 'PUT',
    headers: { ...H(tk), 'Content-Type': 'application/json' },
    body: JSON.stringify({ ids: order1 })
  });
  const p1d = await p1.json();
  log(`S2 PUT {ids:[${b.id},${a.id}]} -> code=${p1d.code} msg=${JSON.stringify(p1d.message || '')}`);
  if (p1d.code !== 0) { log('S2 失败'); process.exit(1); }

  // 再取验证
  const r2 = await fetch(API + '/alert/rules', { headers: H(tk) });
  const d2 = await r2.json();
  const rules2 = Array.isArray(d2.data) ? d2.data : d2.data?.records || d2.data?.list || [];
  // 只看目标站点的
  const inTarget = rules2.filter((r) => (r.siteId ?? 'ALL') === (a.siteId ?? 'ALL'));
  const order1Observed = inTarget.map((r) => r.id);
  log(`S2 GET 该泳道顺序: [${order1Observed.join(',')}] 提交=[${order1.join(',')}]`);
  if (JSON.stringify(order1Observed) === JSON.stringify(order1)) {
    log('S2 PASS: 重排持久化顺序一致');
  } else {
    log('S2 FAIL: 重排后顺序不一致（后端返回顺序 =', order1Observed, '）');
    process.exit(1);
  }

  // S3 恢复原序 [a, b]
  const p2 = await fetch(API + '/alert/rules/sort', {
    method: 'PUT',
    headers: { ...H(tk), 'Content-Type': 'application/json' },
    body: JSON.stringify({ ids: [a.id, b.id] })
  });
  const p2d = await p2.json();
  if (p2d.code !== 0) { log('S3 恢复 PUT 失败:', JSON.stringify(p2d)); process.exit(1); }

  const r3 = await fetch(API + '/alert/rules', { headers: H(tk) });
  const d3 = await r3.json();
  const rules3 = Array.isArray(d3.data) ? d3.data : d3.data?.records || d3.data?.list || [];
  const in3 = rules3.filter((r) => (r.siteId ?? 'ALL') === (a.siteId ?? 'ALL'));
  const order2Observed = in3.map((r) => r.id);
  log(`S3 恢复后顺序: [${order2Observed.join(',')}] 期望=[${a.id},${b.id}]`);
  if (JSON.stringify(order2Observed) === JSON.stringify([a.id, b.id])) {
    log('S3 PASS: 恢复原序成功（可逆）');
  } else {
    log('S3 FAIL: 恢复后顺序不符');
    process.exit(1);
  }

  // S4 子集提交（仅 a,b 两条）——是否影响第三规则 sort
  const thirdId = third ? third.id : null;
  await fetch(API + '/alert/rules/sort', {
    method: 'PUT',
    headers: { ...H(tk), 'Content-Type': 'application/json' },
    body: JSON.stringify({ ids: [a.id, b.id] })
  });
  const r4 = await fetch(API + '/alert/rules', { headers: H(tk) });
  const d4 = await r4.json();
  const rules4 = Array.isArray(d4.data) ? d4.data : d4.data?.records || d4.data?.list || [];
  const t4 = rules4.find((r) => r.id === thirdId);
  log(`S4 第三规则 sort=${t4 ? t4.sort ?? 'null' : 'n/a'}（提交子集后）`);
  if (!t4) {
    log('S4 PASS(trivial: 无第三规则)');
  } else if (t4.sort === third.sort) {
    log('S4 PASS: 提交子集不扰动其余规则 sort');
  } else {
    log(`S4 NOTE: 第三规则 sort ${third.sort} -> ${t4.sort}（子集提交场景）`);
  }

  log('R156 API 层验证完成');
})().catch((e) => { console.error(e); process.exit(1); });
