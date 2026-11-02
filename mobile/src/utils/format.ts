/** 数值格式化：后端无数据时字段缺省，统一显示 --，避免把缺数据显示成 0 误导用户 */
export function fmtNum(v: number | null | undefined, digits = 2): string {
  return typeof v === 'number' && Number.isFinite(v) ? v.toFixed(digits) : '--'
}

/** ISO 本地时间（2026-11-02T12:33:55.037）→ 2026-11-02 12:33 */
export function fmtTime(v?: string | null): string {
  if (!v) return '--'
  return v.replace('T', ' ').slice(0, 16)
}
