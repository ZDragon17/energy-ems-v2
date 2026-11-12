import request from './request'

/** 对应后端 BillMonthly 实体 */
export interface BillMonthly {
  id: number
  siteId: number
  /** yyyy-MM */
  billMonth: string
  kwh: number | null
  energyFee: number | null
  demandFee: number | null
  totalFee: number | null
  /** generated / confirmed */
  status: string | null
}

/** 对应后端 BillDaily 实体 */
export interface BillDaily {
  id: number
  siteId: number
  /** yyyy-MM-dd */
  billDate: string
  kwh: number | null
  peakKwh: number | null
  flatKwh: number | null
  valleyKwh: number | null
  energyFee: number | null
  demandFee: number | null
  totalFee: number | null
  /** 本单为冲正单时指向原单 */
  reversedOf: number | null
  reversalReason: string | null
}

/** 对应后端 BillingJobRecord：生成接口 HTTP 成功不代表计费成功，须看 status */
export interface BillingJob {
  jobId: string
  jobType: string
  siteId: number
  period: string
  billVersion: number
  /** pending / running / success / failed */
  status: string
  resultSnippet?: string | null
  errorMsg?: string | null
}

export interface BillPage<T> {
  records?: T[]
  total?: number
}

export function listMonthlyBills(params: { siteId?: number; year?: number }) {
  return request.get<unknown, BillMonthly[]>('/billing/monthly', { params })
}

export function pageDailyBills(params: {
  siteId?: number
  start?: string
  end?: string
  page: number
  size: number
}) {
  return request.get<unknown, BillPage<BillDaily>>('/billing/daily', { params })
}

/** billVersion 不传，后端缺省 1 */
export function generateDailyBill(data: { siteId: number; date: string; billVersion?: number }) {
  return request.post<unknown, BillingJob>('/billing/daily/generate', data)
}

/** 注意后端字段名是 yyyyMM（非 month） */
export function generateMonthlyBill(data: { siteId: number; yyyyMM: string; billVersion?: number }) {
  return request.post<unknown, BillingJob>('/billing/monthly/generate', data)
}

/** 导出日账单（xlsx blob）：与日账单列表同筛选口径（站点 + 日期区间） */
export function exportDailyBills(params: { siteId?: number; start?: string; end?: string }) {
  return request.get('/billing/export/daily', { responseType: 'blob', params })
}
