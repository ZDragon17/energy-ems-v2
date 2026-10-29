import request from './request'

export interface RevenueItem {
  period: string // 日期或月份
  energy: number // 发电量 kWh
  revenue: number // 收益 元
  selfUse: number // 自用电费收益
  gridFeed: number // 上网电费收益
  subsidy: number // 补贴收益
}

export interface RevenueSummary {
  totalEnergy: number
  totalRevenue: number
  selfUseRatio: number
  gridFeedRatio: number
  subsidyRatio: number
}

/** GET /api/report/revenue?type=day|month */
export function getRevenueReport(type: 'day' | 'month') {
  return request<{ list: RevenueItem[]; summary: RevenueSummary }>({
    url: '/report/revenue',
    data: { type }
  })
}
