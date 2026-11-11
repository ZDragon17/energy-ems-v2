/**
 * R176：前端 API 死接口普查
 * 扫描 frontend/src/api/*.ts 的导出函数/常量，统计在 views/components/layouts/stores/router 中的引用，
 * 列出零引用项，供「功能缺口补齐 vs 合理预留」判定。
 */
const fs = require('fs')
const path = require('path')
const ROOT = process.cwd()
const API_DIR = path.join(ROOT, 'frontend/src/api')
const SRC = path.join(ROOT, 'frontend/src')

function walk(dir, out = []) {
  for (const f of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, f.name)
    if (f.isDirectory()) walk(p, out)
    else if (/\.(ts|vue|js)$/.test(f.name)) out.push(p)
  }
  return out
}

const apiFiles = fs.readdirSync(API_DIR).filter((f) => f.endsWith('.ts'))
const consumers = []
for (const sub of ['views', 'components', 'layouts', 'stores', 'router', 'composables', 'utils', 'constants']) {
  const d = path.join(SRC, sub)
  if (fs.existsSync(d)) consumers.push(...walk(d))
}
const consumerText = new Map()
for (const f of consumers) consumerText.set(f, fs.readFileSync(f, 'utf8'))

const exported = []
for (const f of apiFiles) {
  const txt = fs.readFileSync(path.join(API_DIR, f), 'utf8')
  const re = /^export\s+(?:async\s+)?(?:function|const)\s+([A-Za-z0-9_]+)/gm
  let m
  while ((m = re.exec(txt))) exported.push({ file: f, name: m[1] })
}

const dead = []
const counts = []
for (const e of exported) {
  let n = 0
  for (const [, txt] of consumerText) {
    // 引用 = 名字符号出现在非定义文件中（import 或调用）
    const re = new RegExp('\\b' + e.name + '\\b', 'g')
    n += (txt.match(re) || []).length
  }
  counts.push({ ...e, n })
  if (n === 0) dead.push(e)
}
console.log('导出符号总数:', exported.length)
console.log('零引用(dead):', dead.length)
for (const d of dead) console.log('  ', d.file + ' :: ' + d.name)
console.log('--- 引用数 1 的项（可能仅 import 未用）---')
for (const c of counts.filter((c) => c.n === 1)) console.log('  ', c.file + ' :: ' + c.name + '  n=1')
