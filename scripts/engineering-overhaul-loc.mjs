import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

const [baseline = '.orca-tmp/source-baseline'] = process.argv.slice(2);
const sourceExtensions = /\.(java|ts|tsx|vue|css|js|mjs|py|ps1|sh|html|xml|sql|json|ya?ml|conf|hocon|properties|example)$/;

function classify(path) {
  if (/\.zip$|^(frontend\/(auto-imports|components)\.d\.ts|[^/]+\/package-lock\.json)$/.test(path)) return 'generated';
  if (/^(simulators\/sunspec\/models\/|backend\/src\/main\/resources\/ocpp\/schemas\/)/.test(path)) return 'third-party';
  if (/^backend\/src\/main\/resources\/db\/migration\//.test(path)) return 'migration';
  if (/\/src\/test\/|\/e2e\/|\.(spec|test)\.[^.]+$|rules-test\.yml$|^scripts\/engineering-overhaul-/.test(path)) return 'verification';
  if (/^(backend\/src\/main\/|frontend\/(src\/|index\.html$)|mobile\/(src\/|index\.html$)|simulators\/)/.test(path) && sourceExtensions.test(path)) return 'runtime';
  if (/^(deploy\/|k8s\/|scripts\/|\.github\/|docker-compose\.yml$)|(^|\/)Dockerfile$/.test(path) && !/\.md$/.test(path)) return 'operations';
  return 'other';
}

function group(path) {
  const java = path.match(/^backend\/src\/main\/java\/com\/energy\/([^/]+)\//);
  return java ? `backend/${java[1]}` : path.split('/')[0];
}

function walk(root, path = '') {
  return readdirSync(join(root, path), { withFileTypes: true }).flatMap((item) => {
    if (item.name === 'target' || item.name === 'node_modules' || item.name === '.orca-tmp') return [];
    const child = path ? `${path}/${item.name}` : item.name;
    return item.isDirectory() ? walk(root, child) : item.isFile() ? [child] : [];
  });
}

function measure(root, paths) {
  const totals = new Map();
  for (const path of paths) {
    const file = join(root, path);
    if (!existsSync(file)) continue;
    const kind = classify(path);
    const key = kind === 'runtime' ? `${kind}/${group(path)}` : kind;
    const content = readFileSync(file);
    const count = totals.get(key) ?? { files: 0, lines: 0, binaryBytes: 0 };
    count.files++;
    if (content.includes(0) || /\.(zip|png)$/.test(path)) count.binaryBytes += content.byteLength;
    else count.lines += content.toString('utf8').split(/\r\n|\n|\r/).filter((line) => line.trim()).length;
    totals.set(key, count);
  }
  return totals;
}

const files = execFileSync('git', ['ls-files', '-z', '--cached', '--others', '--exclude-standard'], { encoding: 'utf8' })
  .split('\0').filter(Boolean);
const before = measure(baseline, walk(baseline));
const after = measure('.', new Set(files));
const keys = [...new Set([...before.keys(), ...after.keys()])].sort();
const rows = keys.map((key) => ({ scope: key, baseline: before.get(key), candidate: after.get(key) }));
const countRuntime = (measurements) => keys.filter((key) => key.startsWith('runtime/'))
  .reduce((sum, key) => sum + (measurements.get(key)?.lines ?? 0), 0);
const runtimeBefore = countRuntime(before);
const runtimeAfter = countRuntime(after);
console.log(JSON.stringify({ runtimeBefore, runtimeAfter, candidatePercent: runtimeAfter * 100 / runtimeBefore, rows }, null, 2));
