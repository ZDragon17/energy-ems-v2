/**
 * R176 精确版：区分「测试专用 / 内部辅助 / 真零引用」
 * 扫描范围扩展到 frontend 全树（含 e2e、tests），并单独统计 api 文件自身内部使用。
 */
const fs = require('fs')
const path = require('path')
const ROOT = process.cwd()
const API_DIR = path.join(ROOT, 'frontend/src/api')
const FE = path.join(ROOT, 'frontend')

function walk(dir, out = []) {
  for (const f of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, f.name)
    if (f.isDirectory()) {
      if (f.name === 'node_modules' || f.name === '.git' || f.name === 'dist') continue
      walk(p, out)
    } else if (/\.(ts|vue|js|spec\.ts)$/.test(f.name)) out.push(p)
  }
  return out
}

const all = walk(FE)
const apiFiles = fs.readdirSync(API_DIR).filter((f) => f.endsWith('.ts')).map((f) => path.join(API_DIR, f))
const apiSet = new Set(apiFiles)

const textOf = new Map()
for (const f of all) if (!apiSet.has(f)) textOf.set(f, fs.readFileSync(f, 'utf8'))

const exported = []
for (const fp of apiFiles) {
  const txt = fs.readFileSync(fp, 'utf8')
  const re = /^export\s+(?:async\s+)?(?:function|const)\s+([A-Za-z0-9_]+)/gm
  let m
  while ((m = re.exec(txt))) exported.push({ file: path.basename(fp), name: m[1], selfText: txt })
}

const DEAD = []
for (const e of exported) {
  const re = new RegExp('\\b' + e.name + '\\b', 'g')
  let nonApi = 0
  const where = []
  for (const [f, txt] of textOf) {
    const n = (txt.match(re) || []).length
    if (n) { nonApi += n; where.push(path.relative(FE, f).replace(/\\/g, '/')) }
  }
  // api 文件自身内部使用次数（减 1 去掉 export 声明本身）
  const selfN = (e.selfText.match(re) || []).length - 1
  if (nonApi === 0) DEAD.push({ ...e, selfN, where })
}
console.log('=== 真正零引用（非 api 目录无任何出现）===')
for (const d of DEAD) console.log(`  ${d.file} :: ${d.name}  (自身内部使用 ${d.selfN} 次)`)
console.log('共', DEAD.length, '项')
console.log('\n=== 仅在测试/规格文件出现（测试专用，非缺口）===')
const testOnly = []
for (const e of exported) {
  const re = new RegExp('\\b' + e.name + '\\b', 'g')
  const hits = []
  for (const [f, txt] of textOf) if ((txt.match(re) || []).length) hits.push(path.relative(FE, f).replace(/\\/g, '/'))
  if (hits.length && hits.every((h) => /spec|test|e2e/i.test(h))) testOnly.push(`${e.file} :: ${e.name} -> ${hits.join(', ')}`)
}
for (const t of testOnly) console.log('  ' + t)
