import request from './request'

export interface DemandDay {
  date: string
  demandFee: number | null
  energyFee: number | null
  totalFee: number | null
  kwh: number | null
  /** 当日最大需量观测值（kW，bill_item 明细；老账单无明细时为 null，不编造 0） */
  maxDemandKw: number | null
}

export interface DemandSummary {
  demandFee: number
  energyFee: number
  totalFee: number
  billDays: number
  /** 正式月需量费合计（bill_monthly.demand_fee；未配置进线表时为 0） */
  formalDemandFee: number
}

export function getDemandSeries(siteId: number, start: string, end: string) {
  return request.get<unknown, DemandDay[]>('/demand/series', { params: { siteId, start, end } })
}

export function getDemandSummary(siteId: number, start: string, end: string) {
  return request.get<unknown, DemandSummary>('/demand/summary', { params: { siteId, start, end } })
}
