import request from './request'
import type { PageResult } from './site'

export interface Device {
  id: number
  siteId?: number
  name: string
  productId?: number
  sn?: string
  protocol?: string
  status?: string
  soc?: number
  powerKw?: number
}

export type StrategyMode = 'STANDARD_ARBITRAGE' | 'DEMAND_PROTECTION' | 'BACKUP_POWER' | 'CHARGE_FIRST'

/** 后端 GET /api/devices 返回裸数组，仅支持 siteId/productId/status 过滤（无分页/关键字） */
export function listDevices(params: { siteId?: number; productId?: number; status?: string } = {}) {
  return request.get<unknown, Device[] | PageResult<Device>>('/devices', { params })
}

export function createDevice(data: Partial<Device>) {
  return request.post('/devices', data)
}

export function updateDevice(id: number, data: Partial<Device>) {
  return request.put(`/devices/${id}`, data)
}

export function deleteDevice(id: number) {
  return request.delete(`/devices/${id}`)
}

export function updateStrategy(deviceId: number, mode: StrategyMode) {
  return request.put('/devices/strategy', { deviceId, mode })
}

/** 导出设备台账（xlsx blob）：与列表同筛选口径（站点），产品维度由后端补齐 */
export function exportDeviceLedger(params: { siteId?: number }) {
  return request.get('/devices/export', { responseType: 'blob', params })
}
