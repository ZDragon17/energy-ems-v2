import request from './request'

export interface RevenueCompositionItem {
  name: string
  value: number
}

export interface MonthlyRevenueResult {
  month: string
  total: number
  items: RevenueCompositionItem[]
}

export function monthlyRevenue(params: { month?: string }) {
  return request.get<unknown, MonthlyRevenueResult>('/billing/monthly', { params })
}

export function getRevenueComposition() {
  return request.get<unknown, RevenueCompositionItem[]>('/billing/composition')
}

export function exportMonthly() {
  return request.get('/billing/export/monthly', { responseType: 'blob' })
}
