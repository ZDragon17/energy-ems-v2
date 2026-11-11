/** R168 补充边界：T5 非法协议落库确认 + T6 列表页编辑(不含 protocol)是否丢协议 */
const BASE = 'http://localhost:8081/api';

async function call(method, path, token, body) {
  const r = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body ? JSON.stringify(body) : undefined
  });
  return r.json();
}
function pickList(j) { const d = j?.data; return Array.isArray(d) ? d : (d?.records ?? d?.list ?? []); }

async function main() {
  const lj = await call('POST', '/auth/login', null, { username: 'admin', password: process.env.E2E_ADMIN_PASSWORD || 'admin123' });
  const token = lj?.data?.token;
  if (!token) throw new Error('登录失败: ' + JSON.stringify(lj));

  const sites = pickList(await call('GET', '/sites?pageNum=1&pageSize=10', token));
  const products = pickList(await call('GET', '/devices/products', token));
  const siteId = sites[0].id, productId = products[0].id;
  const ts = Date.now() % 10000000;
  const created = [];

  try {
    // 建 iec104 设备
    const sn = 'R168-EDGE-' + ts;
    const c = await call('POST', '/devices', token, { siteId, productId, sn, name: 'R168边界', protocol: 'iec104' });
    if (c.code !== 0) throw new Error('建设备失败: ' + JSON.stringify(c));
    const id = c.data.id;
    created.push(id);
    console.log('base device id=' + id + ' protocol=' + c.data.protocol);

    // T6: 模拟列表页 onSave payload（不含 protocol）PUT 编辑改名
    const u = await call('PUT', '/devices/' + id, token, {
      name: 'R168边界-已改名', productId, sn, siteId   // 故意不带 protocol
    });
    const g = await call('GET', '/devices/' + id, token);
    console.log('T6 edit-without-protocol: update code=' + u.code + ' -> detail protocol=' + JSON.stringify(g.data?.protocol));
    console.log('T6 结论: ' + (g.data?.protocol === 'iec104' ? '协议保留 ✓' : (g.data?.protocol == null ? '协议被清空 ✗ 缺陷' : '协议变为 ' + g.data?.protocol)));

    // T5: 非法协议确认
    const snBad = 'R168-BAD-' + ts;
    const cb = await call('POST', '/devices', token, { siteId, productId, sn: snBad, name: 'R168非法', protocol: 'no-such-protocol' });
    console.log('T5 bad protocol: code=' + cb.code + ' stored=' + cb.data?.protocol);
    if (cb.data?.id) created.push(cb.data.id);

    console.log('DONE');
  } finally {
    for (const id of created) { const d = await call('DELETE', '/devices/' + id, token); console.log('cleanup ' + id + ' code=' + d.code); }
  }
}
main().catch(e => { console.error('FAIL:', e.message); process.exit(1); });
