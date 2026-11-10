import request from './request'
import type { PageResult } from './alert'

/** 后端 RevenueDaily（金额单位：元） */
export interface RevenueDaily {
  id: number
  siteId: number
  revenueDate: string
  arbitrageFee?: number // 峰谷套利
  demandSaveFee?: number // 需量节省
  chargeFee?: number // 充电收入
  serviceFee?: number // 服务费
  total?: number
  reversedOf?: number // 非空表示这是一条冲正记录
  reversalReason?: string
}

/** 后端 BillMonthly */
export interface BillMonthly {
  id: number
  siteId: number
  billMonth: string // yyyy-MM
  kwh?: number
  energyFee?: number
  demandFee?: number
  totalFee?: number
  status?: string
}

/** 后端 SiteVO（只取移动端用到的字段） */
export interface SiteItem {
  id: number
  name: string
  type?: string
  address?: string
}

/** GET /api/revenue/daily 日收益分页（按日期倒序；返回完整分页对象） */
export function getDailyRevenue(siteId: number, page = 1, size = 31) {
  return request<PageResult<RevenueDaily>>({ url: '/revenue/daily', data: { siteId, page, size } })
}

/** 取日收益记录数组（页面用） */
export async function getDailyRevenueList(siteId: number): Promise<RevenueDaily[]> {
  return (await getDailyRevenue(siteId)).records
}

/** GET /api/billing/monthly 月账单列表（year 不传 = 全部） */
export function getMonthlyBills(siteId: number) {
  return request<BillMonthly[]>({ url: '/billing/monthly', data: { siteId } })
}

/** GET /api/sites 可见站点（后端分页参数为 pageNum/pageSize） */
export function getSites() {
  return request<PageResult<SiteItem>>({ url: '/sites', data: { pageNum: 1, pageSize: 100 } })
}
