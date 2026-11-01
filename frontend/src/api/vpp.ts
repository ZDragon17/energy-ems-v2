import request from './request'

/**
 * VPP 域契约：后端三接口均返回裸数组（非分页），分页由前端客户端切片。
 * 字段名与后端实体（VppSigning/VppDispatch/VppSettlement）一一对应。
 */
export interface VppSigning {
  id: number
  siteId: number
  adjustableKw: number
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
}

export function listSignings(siteId?: number) {
  return request.get<unknown, VppSigning[]>('/vpp/signings', { params: { siteId } })
}

export function listDispatches(signingId?: number) {
  return request.get<unknown, VppDispatch[]>('/vpp/dispatches', { params: { signingId } })
}

export function listSettlements(signingId?: number) {
  return request.get<unknown, VppSettlement[]>('/vpp/settlements', { params: { signingId } })
}
