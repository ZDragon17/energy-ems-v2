import request from './request'

export interface DemandDay {
  date: string
  demandFee: number | null
  energyFee: number | null
  totalFee: number | null
  kwh: number | null
}

export interface DemandSummary {
  demandFee: number
  energyFee: number
  totalFee: number
  billDays: number
}

export function getDemandSeries(siteId: number, start: string, end: string) {
  return request.get<unknown, DemandDay[]>('/demand/series', { params: { siteId, start, end } })
}

export function getDemandSummary(siteId: number, start: string, end: string) {
  return request.get<unknown, DemandSummary>('/demand/summary', { params: { siteId, start, end } })
}
