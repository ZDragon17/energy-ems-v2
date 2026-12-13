import request from './request'

/** 对应后端 ComputedPoint（computed_point 表） */
export interface ComputedPoint {
  id?: number
  siteId: number
  code: string
  name: string
  expression: string
  unit?: string
  /** hour | day（day 仅支持 SUM） */
  period: 'hour' | 'day'
  /** SUM（电量类）| AVG（功率类，仅 hour） */
  aggregation: 'SUM' | 'AVG'
  enabled?: number
}

export interface ComputedPointValue {
  time: string
  value: number | null
  unit?: string
}

/** 站点虚拟点位列表 */
export function listComputedPoints(siteId: number) {
  return request.get<unknown, ComputedPoint[]>('/computed-points', { params: { siteId } })
}

export function createComputedPoint(data: ComputedPoint) {
  return request.post<unknown, ComputedPoint>('/computed-points', data)
}

export function updateComputedPoint(id: number, data: ComputedPoint) {
  return request.put<unknown, ComputedPoint>(`/computed-points/${id}`, data)
}

export function deleteComputedPoint(id: number) {
  return request.delete(`/computed-points/${id}`)
}

/** 点位曲线；value 为 null 表示该桶缺数（引用缺数或除零），图表留空不补 0 */
export function getComputedPointValues(siteId: number, code: string, start?: string, end?: string) {
  return request.get<unknown, ComputedPointValue[]>('/computed-points/values', {
    params: { siteId, code, start, end }
  })
}
