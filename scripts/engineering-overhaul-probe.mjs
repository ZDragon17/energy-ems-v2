import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { performance } from 'node:perf_hooks';

const [size, port, database, javaPid, anchor] = process.argv.slice(2);
const { PROBE_PSQL, PROBE_PG_PORT, PROBE_PG_USER, PROBE_PASSWORD } = process.env;
const scales = {
  small: { devices: 4, background: 100, sampleSeconds: 300, frames: 400, reads: 40, concurrency: 4 },
  steady: { devices: 32, background: 10000, sampleSeconds: 15, frames: 16000, reads: 400, concurrency: 24 },
};
const load = scales[size];
assert(load && port && database && javaPid && anchor && PROBE_PSQL && PROBE_PG_PORT && PROBE_PG_USER && PROBE_PASSWORD,
  'Usage: node scripts/engineering-overhaul-probe.mjs small|steady app-port database java-pid ISO-local-anchor; see engineering report for PROBE_*');
assert.match(database, /^ems_(base|candidate)(_(small|steady))?$/);
assert.match(javaPid, /^\d+$/);
const ingest = '/api/devices/telemetry';
const billing = '/api/billing/monthly/generate';
const curve = '/api/revenue/power-curve';
const overview = '/api/platform/overview';
const monthly = '/api/billing/monthly';
const url = `http://127.0.0.1:${port}`;
const pg = ['-X', '-h', '127.0.0.1', '-p', PROBE_PG_PORT, '-U', PROBE_PG_USER, '-d', database, '-v', 'ON_ERROR_STOP=1', '-qAt'];

function sql(query) {
  return execFileSync(PROBE_PSQL, [...pg, '-c', query], { encoding: 'utf8' }).trim();
}

function javaSample() {
  const command = `Get-Process -Id ${javaPid} | Select-Object CPU,WorkingSet64,PeakWorkingSet64 | ConvertTo-Json -Compress`;
  return JSON.parse(execFileSync('powershell.exe', ['-NoProfile', '-Command', command], { encoding: 'utf8' }));
}

async function request(path, token, body, code = 0) {
  const response = await fetch(url + path, {
    method: body === undefined ? 'GET' : 'POST',
    headers: {
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(180_000),
  });
  const json = await response.json();
  assert.equal(response.status, code || 200, `${path} ${response.status}: ${json.message ?? json.msg ?? ''}`);
  assert.equal(json.code, code, `${path} result code: ${json.message ?? json.msg ?? ''}`);
  return json.data;
}

function percentile(values, fraction) {
  const sorted = values.toSorted((a, b) => a - b);
  return sorted[Math.ceil(sorted.length * fraction) - 1];
}

async function concurrent(total, concurrency, task) {
  let next = 0;
  const durations = new Array(total);
  await Promise.all(Array.from({ length: concurrency }, async () => {
    while (next < total) {
      const i = next++;
      const start = performance.now();
      await task(i);
      durations[i] = performance.now() - start;
    }
  }));
  return durations;
}

function dbSample() {
  return JSON.parse(sql(`SELECT json_build_object(
    'calls', COALESCE(SUM(calls), 0), 'rows', COALESCE(SUM(rows), 0),
    'sharedHit', COALESCE(SUM(shared_blks_hit), 0), 'sharedRead', COALESCE(SUM(shared_blks_read), 0),
    'readMillis', COALESCE(SUM(shared_blk_read_time), 0), 'walBytes', COALESCE(SUM(wal_bytes), 0),
    'telemetryInsertStatements', COALESCE(SUM(calls) FILTER (WHERE query LIKE 'INSERT INTO device_telemetry%'), 0))
    FROM pg_stat_statements WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database())
      AND query NOT LIKE '%pg_stat_statements%' AND query NOT LIKE 'SELECT count(*) FROM device_telemetry WHERE device_sn LIKE%'`));
}

async function phase(name, task) {
  const processBefore = javaSample();
  const dbBefore = dbSample();
  const start = performance.now();
  const { durations, ...extra } = await task(start);
  const elapsedMs = performance.now() - start;
  const dbAfter = dbSample();
  const processAfter = javaSample();
  console.log(JSON.stringify({ name, n: durations.length, elapsedMs, requestsPerSecond: durations.length * 1000 / elapsedMs,
    p50Ms: percentile(durations, 0.50), p95Ms: percentile(durations, 0.95),
    cpuSeconds: processAfter.CPU - processBefore.CPU, rssBytes: processAfter.WorkingSet64,
    peakRssBytes: processAfter.PeakWorkingSet64,
    database: Object.fromEntries(Object.entries(dbAfter).map(([key, value]) => [key, value - dbBefore[key]])), ...extra }));
}

const fixture = new URL('./engineering-overhaul-fixture.sql', import.meta.url);
execFileSync(PROBE_PSQL, [...pg, '-v', `ingest_devices=${load.devices}`, '-v', `background_devices=${load.background}`,
  '-v', `sample_seconds=${load.sampleSeconds}`, '-f', process.platform === 'win32' ? decodeURIComponent(fixture.pathname.slice(1)) : fixture.pathname],
  { stdio: ['ignore', 'ignore', 'inherit'] });
const user = await request('/api/auth/login', null, { username: 'admin', password: PROBE_PASSWORD });
const scoped = await request('/api/auth/login', null, { username: 'probe-scoped', password: PROBE_PASSWORD });
const keys = [];
for (let i = 1; i <= load.devices; i++) {
  keys.push((await request(`/api/device-auth/devices/${940000 + i}/keys`, user.token, null)).key);
}
const when = new Date(`${anchor}+08:00`);
assert(Number.isFinite(+when), 'anchor must be a local Asia/Shanghai time, without an offset');
function send(i, offset) {
  const device = i % load.devices;
  const time = new Date(+when + 8 * 3600_000 + offset + i).toISOString().slice(0, -1);
  return request(ingest, keys[device], { sn: `PROBE-IN-${device + 1}`, metric: 'activePower', value: 75, ts: time });
}
function persisted() {
  return Number(sql("SELECT count(*) FROM device_telemetry WHERE device_sn LIKE 'PROBE-IN-%' AND metric = 'activePower'"));
}
async function awaitRows(count) {
  const deadline = performance.now() + 45_000;
  let rows;
  do {
    rows = persisted();
    if (rows >= count) break;
    await new Promise((resolve) => setTimeout(resolve, 100));
  } while (performance.now() < deadline);
  assert.equal(rows, count, 'All acknowledged rows must reach durable storage exactly once');
}

const warm = 2 * load.devices;
await concurrent(warm, load.concurrency, (i) => send(i, -20_000));
await awaitRows(warm);
await request(overview, scoped.token, undefined, 403);
await request(`${monthly}?siteId=931002`, scoped.token, undefined, 403);
await request(`${monthly}?siteId=931011`, scoped.token, undefined, 403);
assert.deepEqual((await request(monthly, scoped.token)).map((row) => row.siteId), [931001]);
for (let i = 0; i < 20; i++) {
  await request(overview, user.token);
  await request(curve, scoped.token);
}
console.log(JSON.stringify({ size, ...load, anchor, warm, initialScope: [931001] }));
await phase('telemetry-http-to-commit', async (start) => {
  const durations = await concurrent(load.frames, load.concurrency, (i) => send(i, 0));
  const acknowledgedMs = performance.now() - start;
  await awaitRows(warm + load.frames);
  return { durations, acknowledgedMs, persistedFrames: load.frames };
});
await send(0, 0);
await new Promise((resolve) => setTimeout(resolve, 700));
assert.equal(persisted(), warm + load.frames, 'Exact replay must not create a row');
await phase('telemetry-scoped-power-curve', async () => ({ durations: await concurrent(load.reads, load.concurrency, async () => {
  const result = await request(curve, scoped.token);
  assert.equal(result.load.length, 24);
  assert(result.load.includes(75), 'durably ingested samples visible through the actual curve endpoint');
}) }));
await phase('platform-overview', async () => ({ durations: await concurrent(load.reads, load.concurrency, async () => {
  const result = await request(overview, user.token);
  assert.equal(result.tenants.find((tenant) => tenant.tenant_id === 930001).site_count, 10);
  assert.equal(result.tenants.find((tenant) => tenant.tenant_id === 930003).tenant_name, '租户 930003');
  assert.equal(result.tenants.find((tenant) => tenant.tenant_id === 930004).tenant_name, 'probe-orphan-user');
  assert(result.licenseExpiring.some((license) => license.tenant_id === 930002 && license.expired));
  assert(result.deviceOnline <= result.deviceCount && result.recentAlerts.length <= 10);
}) }));
await phase('monthly-scoped-list', async () => ({ durations: await concurrent(load.reads, load.concurrency, async () => {
  assert.deepEqual((await request(monthly, scoped.token)).map((row) => row.siteId), [931001]);
}) }));

const billingRequest = (siteId) => ({ siteId, yyyyMM: '2026-10' });
const jobs = new Map();
async function generate(site) {
  const job = await request(billing, user.token, billingRequest(site));
  assert.equal(job.status, 'success');
  assert.match(job.resultSnippet, /^fp=[a-f0-9]{16};total=4110\.00$/);
  jobs.set(site, job.jobId);
}
await generate(931002);
await request(billing, user.token, billingRequest(931002));
const billingSites = [931003, 931004, 931005, 931006];
await phase('monthly-generate', async () => ({ durations: await concurrent(billingSites.length, 1, (i) => generate(billingSites[i])) }));
await phase('monthly-rerun', async () => ({ durations: await concurrent(load.reads, load.concurrency, async (i) => {
  const site = billingSites[i % billingSites.length];
  const job = await request(billing, user.token, billingRequest(site));
  assert.equal(job.jobId, jobs.get(site));
  assert.match(job.resultSnippet, /^fp=[a-f0-9]{16};total=4110\.00$/);
}) }));
assert.equal(Number(sql("SELECT count(*) FROM bill_monthly WHERE site_id BETWEEN 931002 AND 931006 AND bill_month = '2026-10' AND total_fee = 4110")), 5);
await request(billing, user.token, billingRequest(931007), 422);
assert.equal(Number(sql('SELECT count(*) FROM bill_monthly WHERE site_id = 931007')), 0);
const separatedPeaks = await request(billing, user.token, billingRequest(931008));
const expectedTotal = database.startsWith('ems_base') ? '7910.00' : '6010.00';
assert.equal(separatedPeaks.resultSnippet.split(';')[1], `total=${expectedTotal}`);
const sampleHour = when.toISOString();
sql(`INSERT INTO device_instance(tenant_id, site_id, product_id, sn, name, status) VALUES
       (930001, 931001, 3, 'PROBE-CURVE-A', 'Probe sparse meter', 'online'),
       (930001, 931001, 3, 'PROBE-CURVE-B', 'Probe frequent meter', 'online');
     WITH bucket AS (SELECT date_trunc('hour', '${sampleHour}'::timestamptz AT TIME ZONE 'Asia/Shanghai') AS hour)
     INSERT INTO device_telemetry(time, device_sn, metric, value)
     SELECT hour + seconds * interval '1 second', sn, 'activePower', kw
     FROM bucket CROSS JOIN (VALUES (21, 'PROBE-CURVE-A', 30), (36, 'PROBE-CURVE-B', 90),
        (51, 'PROBE-CURVE-B', 90), (66, 'PROBE-CURVE-B', 90)) AS readings(seconds, sn, kw)`);
const unbalancedCurve = await request(curve, scoped.token);
const hourLabel = new Date(+when + 8 * 3600_000).toISOString().slice(11, 13) + ':00';
const unbalancedLoad = unbalancedCurve.load[unbalancedCurve.hours.indexOf(hourLabel)];
if (database.startsWith('ems_candidate')) {
  assert.equal(unbalancedLoad, 195, 'Each meter contributes its own average regardless of sample density');
} else {
  assert(Number.isFinite(unbalancedLoad) && unbalancedLoad < 90, 'Baseline averages raw samples across meters');
}
console.log(JSON.stringify({ separatedPeaks: separatedPeaks.resultSnippet, expectedDemandKw: 150, unbalancedLoad,
  cases: ['exact replay', 'incomplete inlet data rejected', 'platform role denied', 'tenant and same-tenant site filter',
    'curve by meter with unequal sample density'] }));
