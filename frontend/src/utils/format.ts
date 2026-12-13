/** 数字/金额/电量展示格式化：全站唯一事实源，禁止页面各自 toFixed */

/** 当前 locale 是否中文（决定超大额缩写单位：亿/万 vs M/K；键与 locales/index.ts STORAGE_KEY 一致） */
function isZhLocale(): boolean {
  try {
    return localStorage.getItem('ems.locale') !== 'en'
  } catch {
    return true
  }
}

/** 金额：千分位 + 2 位小数；超大额缩写（中文 亿/万，en 走 M/K） */
export function fmtMoney(v: number | null | undefined): string {
  if (v == null || Number.isNaN(v)) return '--'
  const abs = Math.abs(v)
  const zh = isZhLocale()
  if (abs >= 1e8) return (v / 1e8).toFixed(2) + (zh ? ' 亿' : '00M')
  if (abs >= 1e4) return zh
    ? (v / 1e4).toFixed(2) + ' 万'
    : v.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
  return v.toLocaleString(zh ? 'zh-CN' : 'en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

/** 电量/功率：合理位数，不输出无意义的 0.00 */
export function fmtNum(v: number | null | undefined, digits = 2): string {
  if (v == null || Number.isNaN(v)) return '--'
  const abs = Math.abs(v)
  if (abs >= 1e6) return (v / 1e6).toFixed(2) + ' M'
  if (abs !== 0 && abs < 0.01) return v.toExponential(1)
  return v.toLocaleString('zh-CN', { maximumFractionDigits: digits })
}

/** 百分比：0-100 数值 + %（不做 /100 换算，后端口径即百分比） */
export function fmtPct(v: number | null | undefined, digits = 1): string {
  if (v == null || Number.isNaN(v)) return '--'
  return v.toFixed(digits) + '%'
}

/**
 * 一天内的时刻（分时电价时段的起止）：'09:00:00' → '09:00'。
 * 数据库 TIME 的 24:00 经 pgjdbc 读出为 '23:59:59.999999999'，直接展示是错的，这里还原为 '24:00'。
 */
export function fmtClock(t: string | null | undefined): string {
  if (!t) return '--'
  if (t >= '23:59:59') return '24:00'
  return t.slice(0, 5)
}

/** 时间：'2026-10-29T22:22:16.567398' → 'MM-DD HH:mm'（当年省略年份） */
export function fmtTime(iso: string | null | undefined, withYear = false): string {
  if (!iso) return '--'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const pad = (n: number) => String(n).padStart(2, '0')
  const ymd = withYear ? `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}` : `${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
  return `${ymd} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}
