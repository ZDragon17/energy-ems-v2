const fs = require('fs');
const path = require('path');

let YAML = null;
for (const p of [path.resolve(process.cwd(), 'node_modules/js-yaml'), 'yaml', 'js-yaml']) {
  try { YAML = require(p); console.log('parser=' + p); break; } catch (_) {}
}
if (!YAML) { console.log('NO_PARSER'); process.exit(2); }

const dir = path.resolve(process.cwd(), '../k8s');
const files = fs.readdirSync(dir).filter(f => /\.ya?ml$/.test(f)).sort();
let bad = 0;
for (const f of files) {
  const text = fs.readFileSync(path.join(dir, f), 'utf8');
  try {
    if (YAML.parseAllDocuments) {
      const docs = YAML.parseAllDocuments(text);
      for (const d of docs) {
        if (d.errors && d.errors.length) throw new Error(d.errors.map(String).join('; '));
      }
    } else {
      YAML.loadAll(text);
    }
    console.log('OK   ' + f);
  } catch (e) {
    bad++;
    console.log('FAIL ' + f + ': ' + e.message);
  }
}
console.log(bad === 0 ? 'ALL_OK count=' + files.length : 'BAD=' + bad);
process.exit(bad === 0 ? 0 : 1);
