// R95 cleanup: restore draft+published layout baseline (c1@(24,96), c3@(648,96)) via API
const http = require('http');
const fs = require('fs');
const pw = fs.readFileSync('.env', 'utf8').split('E2E_ADMIN_PASSWORD=')[1].split(/\r?\n/)[0];

function req(method, path, body, token) {
  return new Promise((resolve, reject) => {
    const data = body ? JSON.stringify(body) : null;
    const r = http.request({ host: 'localhost', port: 8081, path: '/api' + path, method,
      headers: Object.assign({ 'Content-Type': 'application/json' },
        data ? { 'Content-Length': Buffer.byteLength(data) } : {},
        token ? { Authorization: 'Bearer ' + token } : {}) },
      (res) => { let b = ''; res.on('data', (c) => b += c); res.on('end', () => resolve({ s: res.statusCode, b })); });
    r.on('error', reject);
    if (data) r.write(data);
    r.end();
  });
}

(async () => {
  const l = await req('POST', '/auth/login', { username: 'admin', password: pw });
  const token = JSON.parse(l.b).data?.token;
  const d = await req('GET', '/dashboards/default', null, token);
  const cfg = JSON.parse(d.b).data;
  const draft = JSON.parse(cfg.draftJson);
  const c1 = draft.cards.find((c) => c.id === 'c1');
  const c3 = draft.cards.find((c) => c.id === 'c3');
  c1.x = 24; c1.y = 96;
  c3.x = 648; c3.y = 96;
  const put = await req('PUT', `/dashboards/${cfg.id}/draft`, { draftJson: JSON.stringify(draft) }, token);
  console.log('PUT_DRAFT>>>', put.s, put.b.slice(0, 120));
  const pub = await req('POST', `/dashboards/${cfg.id}/publish`, null, token);
  console.log('PUBLISH>>>', pub.s, pub.b.slice(0, 120));
  const v = await req('GET', '/dashboards/default', null, token);
  const vc = JSON.parse(v.b).data;
  const vd = JSON.parse(vc.draftJson).cards.map((c) => `${c.id}:${Math.round(c.x)},${Math.round(c.y)}`);
  const vp = vc.publishedJson ? JSON.parse(vc.publishedJson).cards.map((c) => `${c.id}:${Math.round(c.x)},${Math.round(c.y)}`) : [];
  console.log('DRAFT>>>', vd.join(' '));
  console.log('PUBLISHED>>>', vp.join(' '));
})();
