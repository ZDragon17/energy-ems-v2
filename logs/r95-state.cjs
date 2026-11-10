// R95 helper: login + GET /api/dashboards/default (published layout state)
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
  const token = JSON.parse(l.b).data?.token || JSON.parse(l.b).data?.accessToken;
  const d = await req('GET', '/dashboards/default', null, token);
  const j = JSON.parse(d.b);
  const cfg = j.data;
  if (!cfg) { console.log('NO_DEFAULT_CONFIG'); return; }
  console.log('CONFIG_ID=' + cfg.id, 'PUBLISH_TIME=' + cfg.publishTime);
  const pub = cfg.publishedJson ? JSON.parse(cfg.publishedJson) : null;
  console.log('PUBLISHED_CARDS>>>', JSON.stringify(pub ? pub.cards.map(c => ({ id: c.id, t: c.title, x: c.x, y: c.y })) : null));
  const draft = cfg.draftJson ? JSON.parse(cfg.draftJson) : null;
  console.log('DRAFT_CARDS>>>', JSON.stringify(draft ? draft.cards.map(c => ({ id: c.id, t: c.title, x: c.x, y: c.y })) : null));
})();
