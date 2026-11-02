import request from './request'

/**
 * VPP 域契约：后端三接口均返回裸数组（非分页），分页由前端客户端切片。
 * 字段名与后端实体（VppSigning/VppDispatch/VppSettlement）一一对应。
 */
export interface VppSigning {
  id: number
  siteId: number
  adjustableKw: number
  /** 容量补偿单价 元/kW·月；空=历史签约无单价，结算走兜底价 */
  capacityPricePerKw?: number | null
  /** 电量补偿单价 元/kWh；空=走兜底价 */
  energyPricePerKwh?: number | null
  startDate: string
  endDate: string
  status: string
}

export interface VppDispatch {
  id: number
  signingId: number
  dispatchDate: string
  reductionKw: number
  hours: number
  remark?: string
}

export interface VppSettlement {
  id: number
  signingId: number
  period: string
  capacityCompensation: number
  energyCompensation: number
  total: number
  /** 本次结算所用容量单价 元/kW·月（V18 起落库；迁移前的历史结算为空） */
  capacityPriceUsed?: number | null
  /** 本次结算所用电量单价 元/kWh */
  energyPriceUsed?: number | null
  /** 单价来源：signing=签约价 / fallback=历史默认价 */
  priceSource?: 'signing' | 'fallback' | null
}

export function listSignings(siteId?: number) {
  return request.get<unknown, VppSigning[]>('/vpp/signings', { params: { siteId } })
}

/** 新建签约（后端 SigningRequest：siteId/adjustableKw 必填，status 缺省 signed） */
export function createSigning(data: Partial<VppSigning>) {
  return request.post<unknown, VppSigning>('/vpp/signings', data)
}

export function updateSigning(id: number, data: Partial<VppSigning>) {
  return request.put<unknown, VppSigning>(`/vpp/signings/${id}`, data)
}

export function deleteSigning(id: number) {
  return request.delete(`/vpp/signings/${id}`)
}

/** 新建调度（后端 DispatchRequest：signingId/dispatchDate/reductionKw/hours 必填） */
export function createDispatch(data: {
  signingId: number
  dispatchDate: string
  reductionKw: number
  hours: number
  remark?: string
}) {
  return request.post<unknown, VppDispatch>('/vpp/dispatches', data)
}

/** 生成结算（period 为 yyyy-MM，空则后端取当前月；同签约同月不可重复） */
export function createSettlement(signingId: number, period?: string) {
  return request.post<unknown, VppSettlement>(`/vpp/settlements/${signingId}`, null, {
    params: { period }
  })
}

export function listDispatches(signingId?: number) {
  return request.get<unknown, VppDispatch[]>('/vpp/dispatches', { params: { signingId } })
}

export function listSettlements(signingId?: number) {
  return request.get<unknown, VppSettlement[]>('/vpp/settlements', { params: { signingId } })
}
