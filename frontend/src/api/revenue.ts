import request from './request'

export interface RevenueOverview {
  todayRevenue: number
  transformerLoadPct: number
  soc: number
  todayChargeKwh: number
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

export function getOverview() {
  return request.get<unknown, RevenueOverview>('/revenue/overview')
}

export function getPowerCurve() {
  return request.get<unknown, PowerCurve>('/revenue/power-curve')
}

export function getEnergyComposition() {
  return request.get<unknown, PieItem[]>('/revenue/energy-composition')
}
