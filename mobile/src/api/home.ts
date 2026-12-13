import request from './request'

/**
 * GET /api/revenue/overview 首页概览（DashboardQueryService.overview）。
 * 口径：最近有数据日的 revenue_daily 合计 + 遥测最新读数；*Stale=true 表示取的是历史数据而非今日。
 * 字段可能缺省（无数据时后端不填），页面需按缺省处理。
 */
export interface HomeOverview {
  todayRevenue?: number // 元
  transformerLoadPct?: number // 变压器负荷率 %
  transformerStale?: boolean
  soc?: number // 储能 SOC %
  socStale?: boolean
  todayChargeKwh?: number // 充电量 kWh
  /** 最近账单日（yyyy-MM-dd，R79）：今日收益/充电量取自该日而非自然日，页面据此渲染副标注；无账单数据时后端返回 null */
  dataDate?: string
}

/** GET /api/revenue/power-curve 最近完整数据日的逐时功率（kW），grid 为负表示上网 */
export interface PowerCurve {
  hours: string[]
  load: number[]
  pv: number[]
  grid: number[]
  dataDate?: string
  stale?: boolean
}

export function getHomeOverview() {
  return request<HomeOverview>({ url: '/revenue/overview' })
}

export function getPowerCurve() {
  return request<PowerCurve>({ url: '/revenue/power-curve' })
}
