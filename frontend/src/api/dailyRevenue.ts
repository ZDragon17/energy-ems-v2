import request from './request'

/** 对应后端 RevenueDaily 实体 */
export interface RevenueDaily {
  id: number
  siteId: number
  /** yyyy-MM-dd */
  revenueDate: string
  /** 峰谷套利收益 */
  arbitrageFee: number | null
  /** 需量管理节省 */
  demandSaveFee: number | null
  /** 充电电费（代收） */
  chargeFee: number | null
  serviceFee: number | null
  total: number | null
  /** 本单为冲正单时指向原单 */
  reversedOf: number | null
  reversalReason: string | null
}

export interface RevenueDailyPage {
  records?: RevenueDaily[]
  total?: number
}

export function pageDailyRevenue(params: {
  siteId?: number
  start?: string
  end?: string
  page: number
  size: number
}) {
  return request.get<unknown, RevenueDailyPage>('/revenue/daily', { params })
}

/** 重算会删除并重写该站点该日已有记录（后端 calculateDaily） */
export function calculateDailyRevenue(data: { siteId: number; date: string }) {
  return request.post<unknown, RevenueDaily>('/revenue/daily/calculate', data)
}
