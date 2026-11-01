import request from './request'

export interface RevenueCompositionItem {
  name: string
  value: number
}

export function getRevenueComposition() {
  return request.get<unknown, RevenueCompositionItem[]>('/billing/composition')
}

export function exportMonthly() {
  return request.get('/billing/export/monthly', { responseType: 'blob' })
}
