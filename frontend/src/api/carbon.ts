import request from './request'

export interface EmissionFactor {
  id?: number
  region: string
  year: number
  media: string
  /** kgCO₂/kWh */
  factor: number
  source?: string
  enabled?: number
}

export interface CarbonDay {
  date: string
  gridKwh: number
  pvKwh: number
  purchaseKwh: number
  emissionKg: number
}

export interface CarbonMonthly {
  days: CarbonDay[]
  totalPurchaseKwh: number
  totalPvKwh: number
  totalEmissionKg: number
  totalEmissionTon: number
  factor: number
  factorSource: string
  note: string
  /** 窗口内是否有日账单数据（false=用户还没生成账单；用于空态区分「无账单」与「电量为0」） */
  hasBillData?: boolean
}

export function getCarbonMonthly(siteId: number, start: string, end: string) {
  return request.get<unknown, CarbonMonthly>('/carbon/monthly', { params: { siteId, start, end } })
}

export function listFactors() {
  return request.get<unknown, EmissionFactor[]>('/carbon/factors')
}

export function createFactor(data: EmissionFactor) {
  return request.post<unknown, EmissionFactor>('/carbon/factors', data)
}

export function updateFactor(id: number, data: EmissionFactor) {
  return request.put<unknown, EmissionFactor>(`/carbon/factors/${id}`, data)
}

export function deleteFactor(id: number) {
  return request.delete(`/carbon/factors/${id}`)
}
