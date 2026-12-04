import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { closeSync, mkdirSync, openSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';

const [variant, size, jar, anchor, port, redisPort, redisDatabase] = process.argv.slice(2);
const { PROBE_PG_PORT, PROBE_PG_USER } = process.env;
assert(['base', 'candidate'].includes(variant) && ['small', 'steady'].includes(size)
  && jar && anchor && port && redisPort && redisDatabase && PROBE_PG_PORT && PROBE_PG_USER,
'Usage: node scripts/engineering-overhaul-run.mjs base|candidate small|steady jar ISO-local-anchor app-port redis-port redis-database');

const label = `${variant}_${size}`;
const database = `ems_${label}`;
const probe = fileURLToPath(new URL('./engineering-overhaul-probe.mjs', import.meta.url));
const run = resolve('.orca-tmp', 'run', label);
mkdirSync(run, { recursive: true });
const log = openSync(resolve(run, 'application.log'), 'w');
const java = spawn('java', [
  '-Xms384m', '-Xmx1536m', '-XX:ActiveProcessorCount=4', '-Duser.timezone=Asia/Shanghai', '-jar', resolve(jar),
  '--server.address=127.0.0.1', `--server.port=${port}`,
  `--spring.datasource.url=jdbc:postgresql://127.0.0.1:${PROBE_PG_PORT}/${database}?callableStatementMode=native&reWriteBatchedInserts=true`,
  `--spring.datasource.username=${PROBE_PG_USER}`, '--spring.datasource.password=',
  '--spring.data.redis.host=127.0.0.1', `--spring.data.redis.port=${redisPort}`,
  `--spring.data.redis.database=${redisDatabase}`, '--spring.data.redis.password=',
  '--energy.simulator.enabled=false', '--energy.billing.schedule-enabled=false', '--energy.bus.enabled=false',
  '--energy.ocpp.compensation-enabled=false', '--energy.ocpp.receipt-purge-enabled=false',
  '--mqtt.enabled=false', '--energy.ai.llm.base-url=',
  ...Array.from({ length: 7 }, (_, index) => {
    const site = index + 2;
    return `--energy.billing.demand.meters-by-site.${931000 + site}=PROBE-BILL-${site}-1,PROBE-BILL-${site}-2`;
  }),
], { cwd: run, stdio: ['ignore', log, log] });
closeSync(log);
let javaError;
java.on('error', (error) => { javaError = error; });

try {
  const deadline = performance.now() + 100_000;
  for (;;) {
    if (javaError) throw javaError;
    if (java.exitCode !== null || performance.now() >= deadline) {
      throw new Error(`Application failed to become ready; see ${resolve(run, 'application.log')}`);
    }
    const health = await fetch(`http://127.0.0.1:${port}/actuator/health/readiness`,
      { signal: AbortSignal.timeout(1500) }).catch(() => null);
    if (health?.ok) {
      await health.text();
      break;
    }
    await health?.text();
    await delay(250);
  }
  const code = await new Promise((accept, reject) => {
    const runner = spawn(process.execPath, [probe, size, port, database, String(java.pid), anchor], { stdio: 'inherit' });
    runner.once('error', reject);
    runner.once('exit', accept);
  });
  assert.equal(code, 0, `Probe exited with ${code}; see ${resolve(run, 'application.log')}`);
} finally {
  java.kill();
}
