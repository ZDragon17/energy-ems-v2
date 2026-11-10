import request from './request'

/** 对应后端 DeviceAssetRecord（资产档案：采购/安装/维保/巡检/更换） */
export interface AssetRecord {
  id: number
  deviceId: number
  recordType: string
  content: string
  operator?: string
  recordTime?: string
  createTime?: string
}

/** 对应后端 DeviceLifecycleEvent（在线/离线/报废等系统事件） */
export interface LifecycleEvent {
  id: number
  deviceId: number
  eventType: string
  detail?: string
  createTime?: string
}

/** 档案登记类型（后端 DeviceAssetRecord 常量：procure/install/maintain/inspect/replace） */
export const RECORD_TYPES = [
  { label: '采购', value: 'procure' },
  { label: '安装', value: 'install' },
  { label: '维保', value: 'maintain' },
  { label: '巡检', value: 'inspect' },
  { label: '更换', value: 'replace' }
] as const

/** 事件类型中文（后端 DeviceLifecycleEvent：register/activate/bind/unbind/offline/scrap） */
export const EVENT_TYPE_LABELS: Record<string, string> = {
  register: '注册',
  activate: '激活',
  bind: '绑定',
  unbind: '解绑',
  offline: '离线',
  scrap: '报废'
}

export function listAssetRecords(deviceId: number | string) {
  return request.get<unknown, AssetRecord[]>(`/devices/${deviceId}/asset-records`)
}

export function listLifecycleEvents(deviceId: number | string) {
  return request.get<unknown, LifecycleEvent[]>(`/devices/${deviceId}/lifecycle-events`)
}

export function addAssetRecord(
  deviceId: number | string,
  data: { recordType: string; content: string; operator?: string }
) {
  return request.post<unknown, AssetRecord>(`/devices/${deviceId}/asset-records`, data)
}

/** 报废（终态不可逆；后端会连带停用设备与吊销密钥，前端必须二次确认） */
export function scrapDevice(deviceId: number | string, data: { reason: string; operator?: string }) {
  return request.post<unknown, void>(`/devices/${deviceId}/scrap`, data)
}

/** 概览计数 {assetRecords, events} */
export function getLifecycleSummary(deviceId: number | string) {
  return request.get<unknown, { assetRecords: number; events: number }>(`/devices/${deviceId}/lifecycle-summary`)
}
