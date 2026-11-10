import request from './request'

/** GET /revenue/overview 实际返回（DashboardQueryService.overview）：stale 标记读数是否过旧 */
export interface RevenueOverview {
  todayRevenue: number
  transformerLoadPct: number | null
  /** true=变压器读数过旧（设备离线/长期无上报），负荷率不可信 */
  transformerStale?: boolean
  soc: number | null
  /** true=SOC 读数过旧 */
  socStale?: boolean
  todayChargeKwh: number
  /** 数据日期（YYYY-MM-DD），旧响应可能缺失 */
  dataDate?: string
}

export interface PowerCurve {
  hours: string[]
  load: number[]
  pv: number[]
  grid: number[]
}

export interface PieItem {
  name: string
  value: number
}

export function getOverview(params?: { tenantId?: number | string }) {
  return request.get<unknown, RevenueOverview>('/revenue/overview', { params })
}

export function getPowerCurve(params?: { tenantId?: number | string }) {
  return request.get<unknown, PowerCurve>('/revenue/power-curve', { params })
}

export function getEnergyComposition(params?: { tenantId?: number | string }) {
  return request.get<unknown, PieItem[]>('/revenue/energy-composition', { params })
}
