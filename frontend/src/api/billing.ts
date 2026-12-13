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

/**
 * 月账单导出。month=yyyy-MM 时后端精确导出单月；不传时按 year（兼容旧调用），
 * 两者都不传导出全部——前端应先校验选择，避免无意义的全量下载。
 */
export function exportMonthly(params: { year?: number; month?: string } = {}) {
  return request.get('/billing/export/monthly', { responseType: 'blob', params })
}
