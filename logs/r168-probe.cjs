/** R168: IEC104 前端接入闭环 API 实证 —— 向导选 iec104 后协议是否真正落库 + 详情回显 + 缺省回落 + 非法值兜底 */
const BASE = 'http://localhost:8081/api';

async function call(method, path, token, body) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined
  });
  return r.json();
}

function pickList(j) {
  const d = j?.data;
  if (Array.isArray(d)) return d;
  return d?.records ?? d?.list ?? [];
}

async function main() {
  // 登录
  const lj = await call('POST', '/auth/login', null, {
    username: 'admin', password: process.env.E2E_ADMIN_PASSWORD || 'admin123'
  });
  const token = lj?.data?.token;
  if (!token) throw new Error('登录失败: ' + JSON.stringify(lj));
  console.log('login ok, token len=' + token.length);
  // 取站点 + 产品模板
  const sj = await call('GET', '/sites?pageNum=1&pageSize=10', token);
  const sites = pickList(sj);
  const pj = await call('GET', '/devices/products', token);
  const products = pickList(pj);
  console.log('sites=' + sites.length + ' products=' + products.length);
  if (!sites.length || !products.length) throw new Error('无站点/产品模板，跳过（需先造基础数据）');
  const siteId = sites[0].id;
  const productId = products[0].id;
  console.log('use siteId=' + siteId + ' productId=' + productId + ' category=' + products[0].category);

  const created = [];
  const ts = Date.now() % 10000000;

  try {
    // T1: 显式 iec104 建设备 → protocol 落库
    const sn1 = 'R168-IEC104-' + ts;
    const c1 = await call('POST', '/devices', token, {
      siteId, productId, sn: sn1, name: 'R168-IEC104验证', protocol: 'iec104'
    });
    console.log('T1 create code=' + c1.code + ' id=' + c1.data?.id + ' protocol=' + c1.data?.protocol);
    if (c1.code !== 0 || c1.data?.protocol !== 'iec104') throw new Error('T1 iec104 未落库: ' + JSON.stringify(c1));
    if (c1.data?.id) created.push(c1.data.id);

    // T2: 详情回显
    const g1 = await call('GET', '/devices/' + c1.data.id, token);
    console.log('T2 detail protocol=' + g1.data?.protocol);
    if (g1.data?.protocol !== 'iec104') throw new Error('T2 详情回显非 iec104');

    // T3: 站点列表可见且 protocol 正确
    const l1 = await call('GET', '/devices?siteId=' + siteId, token);
    const hit = pickList(l1).find(d => d.sn === sn1);
    console.log('T3 list hit=' + !!hit + ' protocol=' + hit?.protocol);
    if (!hit || hit.protocol !== 'iec104') throw new Error('T3 列表回显缺失/错误');

    // T4: 不传 protocol → 回落 mqtt
    const sn2 = 'R168-DEFAULT-' + ts;
    const c2 = await call('POST', '/devices', token, {
      siteId, productId, sn: sn2, name: 'R168缺省协议'
    });
    console.log('T4 no-protocol create code=' + c2.code + ' protocol=' + c2.data?.protocol);
    if (c2.data?.id) created.push(c2.data.id);
    if (c2.data?.protocol !== 'mqtt') console.log('T4 注意：缺省 protocol=' + c2.data?.protocol + '（预期 mqtt）');

    // T5: 非法 protocol 是否被引擎容忍（记录，不判失败）
    const sn3 = 'R168-BADPROTO-' + ts;
    const c3 = await call('POST', '/devices', token, {
      siteId, productId, sn: sn3, name: 'R168非法协议', protocol: 'no-such-protocol'
    });
    console.log('T5 bad-protocol create code=' + c3.code + ' protocol=' + c3.data?.protocol + ' msg=' + (c3.message || ''));
    if (c3.data?.id) created.push(c3.data.id);

    console.log('ALL PASS (核心断言 T1/T2/T3)');
  } finally {
    // 清理
    for (const id of created) {
      const d = await call('DELETE', '/devices/' + id, token);
      console.log('cleanup id=' + id + ' code=' + d.code);
    }
  }
}

main().catch(e => { console.error('FAIL:', e.message); process.exit(1); });
