import request from './request'

export interface RevenueCompositionItem {
  /** 稳定业务标识：energyFee / demandFee / serviceFee；前端按 code 匹配，name 仅作显示 */
  code: string
  name: string
  value: number
  /** 数据所属账期 yyyy-MM（最新月账单所在月，不一定是自然当月） */
  month?: string
}

export function getRevenueComposition() {
  return request.get<unknown, RevenueCompositionItem[]>('/billing/composition')
}

export function exportMonthly(year?: number) {
  return request.get('/billing/export/monthly', { responseType: 'blob', params: { year } })
}
