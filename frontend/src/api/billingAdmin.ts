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
  /** generated / confirmed / paid */
  status: string | null
  billingPeriodId?: number | null
  meterScope?: string | null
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

/** 收款登记（POST /billing/monthly/{id}/payments）；paidAt 带时区（OffsetDateTime） */
export interface BillPaymentSave {
  amount: number
  /** ISO 带时区时间，例如 2026-11-20T14:30:00+08:00 */
  paidAt: string
  /** bank / alipay / wechat / offline / other */
  method: string
  /** 外部流水号（同一账单内唯一，可空） */
  reference?: string
  invoiceNo?: string
  /** ISO 带时区时间，可空 */
  invoiceAt?: string
  note?: string
  /** 稳定幂等键（UUID）：同一笔收款重试必须复用，勿重新生成；后端实体同名字段 */
  requestKey?: string
}

/** 对应后端 BillPayment 实体（响应不含已撤销行） */
export interface BillPayment {
  id: number
  billMonthlyId: number
  amount: number
  paidAt: string
  method: string
  reference: string | null
  invoiceNo: string | null
  invoiceAt: string | null
  note: string | null
  requestKey: string | null
  createBy: number | null
  createTime: string | null
  revokedAt?: string | null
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

/** 生成账单确认：generated → confirmed（CAS，重复确认幂等） */
export function confirmMonthlyBill(id: number) {
  return request.post<unknown, BillMonthly>(`/billing/monthly/${id}/confirm`)
}

export function closeMonthlyBill(id: number) {
  return request.post<unknown, BillMonthly>(`/billing/monthly/${id}/close`)
}

export function listPayments(billId: number) {
  return request.get<unknown, BillPayment[]>(`/billing/monthly/${billId}/payments`)
}

/** 收款登记：requestKey 稳定复用可实现服务端幂等重放（同 content 不重复入库） */
export function registerPayment(billId: number, data: BillPaymentSave) {
  return request.post<unknown, BillPayment>(`/billing/monthly/${billId}/payments`, data)
}

/** 误录撤销：服务端保留行（revoked_at=now）并从合计中剔除 */
export function deletePayment(billId: number, paymentId: number) {
  return request.delete(`/billing/monthly/${billId}/payments/${paymentId}`)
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
