import request, { type PageResult } from './request'

/** 充电桩运行视图（后端 OcppAdminController 聚合） */
export interface OcppCharger {
  id: number
  chargePointId: string
  deviceId: number
  sn: string
  siteId: number | null
  online: boolean
  bootStatus: string
  firmwareVersion?: string
  heartbeatAt?: string
  /** 活跃事务数（Started/Updated） */
  sessions: number
}

/** 设备 API-Key 元数据（哈希不返回，明文仅签发/轮换时一次性返回） */
export interface DeviceKeyRow {
  id: number
  keySuffix: string
  status: string
  expireAt?: string
  lastUsedAt?: string
  createTime?: string
}

/** 幂等回执摘要（响应体只给 hash，不回显原文） */
export interface OcppReceipt {
  id: number
  messageId: string
  action: string
  responseDigest: string
  completed: boolean
  createTime?: string
}

/** OCPP 事务（结算权威表） */
export interface OcppTransaction {
  id: number
  transactionId: string
  connectorId: number
  idToken?: string
  status: string
  startedAt?: string
  endedAt?: string
  startKwh?: string
  endKwh?: string
  energyKwh?: string
  stopReason?: string
  chargeSessionId?: number | null
}

/** 变量定位（OCPP ComponentType / VariableType） */
export interface OcppVariable {
  component: { name: string; instance?: string }
  variable: { name: string; instance?: string }
  attributeType?: string
  attributeValue?: string
}

/** 桩应答 payload（官方 Response 结构，原样透传） */
export type OcppResponse = Record<string, unknown>

export function listChargePoints(params: { page: number; size: number; keyword?: string }) {
  return request.get<unknown, PageResult<OcppCharger>>('/ocpp/charge-points', { params })
}

export function bindChargePoint(data: { chargePointId: string; deviceId: number }) {
  return request.post('/ocpp/charge-points', data)
}

export function unbindChargePoint(cpId: string) {
  return request.delete(`/ocpp/charge-points/${encodeURIComponent(cpId)}`)
}

export function listKeys(cpId: string) {
  return request.get<unknown, DeviceKeyRow[]>(
    `/ocpp/charge-points/${encodeURIComponent(cpId)}/keys`
  )
}

export function issueKey(cpId: string) {
  return request.post<unknown, { key: string }>(
    `/ocpp/charge-points/${encodeURIComponent(cpId)}/keys`
  )
}

export function revokeKey(keyId: number) {
  return request.delete(`/ocpp/keys/${keyId}`)
}

export function rotateKey(keyId: number) {
  return request.post<unknown, { key: string }>(`/ocpp/keys/${keyId}/rotate`)
}

export function listReceipts(cpId: string, limit = 50) {
  return request.get<unknown, OcppReceipt[]>(
    `/ocpp/charge-points/${encodeURIComponent(cpId)}/receipts`, { params: { limit } }
  )
}

export function listTransactions(cpId: string, limit = 50) {
  return request.get<unknown, OcppTransaction[]>(
    `/ocpp/charge-points/${encodeURIComponent(cpId)}/transactions`, { params: { limit } }
  )
}

const commandUrl = (cpId: string, command: string) =>
  `/ocpp/charge-points/${encodeURIComponent(cpId)}/commands/${command}`

export function startTransaction(cpId: string, data: { remoteStartId: number; evseId: number; idToken?: string }) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'start'), data)
}

export function stopTransaction(cpId: string, transactionId: string) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'stop'), { transactionId })
}

export function changeAvailability(cpId: string, data: { operationalStatus: string; evseId?: number; connectorId?: number }) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'change-availability'), data)
}

export function resetCharger(cpId: string, type: 'Immediate' | 'OnIdle') {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'reset'), { type })
}

export function unlockConnector(cpId: string, connectorId: number, evseId = 1) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'unlock-connector'), { connectorId, evseId })
}

export function triggerMessage(cpId: string, requestedMessage: string) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'trigger-message'), { requestedMessage })
}

export function clearCache(cpId: string) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'clear-cache'))
}

export function getVariables(cpId: string, variables: OcppVariable[]) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'get-variables'), { getVariableData: variables })
}

export function setVariables(cpId: string, variables: OcppVariable[]) {
  return request.post<unknown, OcppResponse>(commandUrl(cpId, 'set-variables'), { setVariableData: variables })
}
