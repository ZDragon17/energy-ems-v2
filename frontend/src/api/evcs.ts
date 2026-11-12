import request from './request'

/** 站点当前生效的充电定价（后端 EvcsPricingVO，接口 /api/evcs/pricing） */
export interface EvcsPricing {
  siteId: number
  /** 电费单价（元/kWh） */
  energyPrice: number
  /** 服务费单价（元/kWh） */
  servicePrice: number
  /** 生效日期 yyyy-MM-dd */
  effectiveDate: string
}

/** 设置充电定价请求（改价=后端失效旧行+插入新行） */
export interface EvcsPricingForm {
  siteId: number
  energyPrice: number
  servicePrice: number
}

/** 查询站点当前生效定价；未配置时后端 data 为 null */
export function getEvcsPricing(siteId: number) {
  return request.get<unknown, EvcsPricing | null>('/evcs/pricing', { params: { siteId } })
}

export function setEvcsPricing(data: EvcsPricingForm) {
  return request.put<unknown, EvcsPricing>('/evcs/pricing', data)
}

/** 充电会话：一次充电的全生命周期（开始/结束/电量/费用），由遥测驱动状态机 */
export interface ChargeSession {
  id: number
  siteId: number
  deviceId: number
  deviceSn: string
  status: 'charging' | 'finished'
  startTime: string
  endTime: string | null
  energyKwh: number | null
  elecFee: number | null
  serviceFee: number | null
  totalFee: number | null
  stopReason: string | null
}

export function listChargeSessions(params: { siteId?: number; status?: string; page: number; size: number }) {
  return request.get<unknown, { records: ChargeSession[]; total: number }>('/evcs/sessions', { params })
}
