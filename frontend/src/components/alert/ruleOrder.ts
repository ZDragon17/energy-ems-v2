import type { AlertRule } from '@/api/alertRule'

/** 「全部站点」泳道/桶的键 */
export const GLOBAL_KEY = 'all'

export const siteKey = (siteId: number | null | undefined) => (siteId == null ? GLOBAL_KEY : String(siteId))

/** 站点泳道顺序：按规则（后端已按 sort 升序）中首次出现的先后；「全部站点」不在其中，恒排最后 */
export function siteOrderOf(rules: AlertRule[]): number[] {
  const ids: number[] = []
  for (const r of rules) {
    if (r.siteId != null && !ids.includes(r.siteId)) ids.push(r.siteId)
  }
  return ids
}

/**
 * 画板落点 → 全量有序 id（含「仅看启用」隐藏的规则，避免只提交可见子集造成 sort 冲突）。
 * 站点桶按现有泳道序、新改绑站点追加其后，「全部站点」桶恒在最后（与后端 ThresholdNode.MATCH_ORDER 一致）。
 *
 * @param rules    全量规则（后端顺序）
 * @param movedId  被拖规则
 * @param siteId   目标站点（null = 全部站点）
 * @param anchorId 落点后的可见规则：插到它前面
 * @param afterId  落在泳道末尾时前一条可见规则：插到它后面（两者都无则追加到桶尾）
 */
export function buildOrder(
  rules: AlertRule[],
  movedId: number,
  siteId: number | null,
  anchorId: number | null,
  afterId: number | null
): number[] {
  const moved = rules.find((r) => r.id === movedId)
  if (!moved) return rules.map((r) => r.id)
  const buckets = new Map<string, AlertRule[]>()
  const bucket = (sid: number | null | undefined) => {
    const k = siteKey(sid)
    let b = buckets.get(k)
    if (!b) {
      b = []
      buckets.set(k, b)
    }
    return b
  }
  for (const sid of siteOrderOf(rules)) bucket(sid)
  for (const r of rules) {
    if (r.id !== movedId) bucket(r.siteId).push(r)
  }
  const target = bucket(siteId)
  const anchorAt = anchorId == null ? -1 : target.findIndex((r) => r.id === anchorId)
  const afterAt = afterId == null ? -1 : target.findIndex((r) => r.id === afterId)
  const pos = anchorAt >= 0 ? anchorAt : afterAt >= 0 ? afterAt + 1 : target.length
  target.splice(pos, 0, moved)
  const global = buckets.get(GLOBAL_KEY) ?? []
  buckets.delete(GLOBAL_KEY)
  return [...[...buckets.values()].flat(), ...global].map((r) => r.id)
}
