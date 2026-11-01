import request from './request'
import type { PageResult } from './site'

export interface Device {
  id: number
  siteId?: number
  name: string
  /** 设备类型经 productId → 产品模板 category 关联（devices 行本身无 type） */
  productId?: number
  type?: string
  status?: string
  soc?: number
  powerKw?: number
}

export type StrategyMode = 'STANDARD_ARBITRAGE' | 'DEMAND_PROTECTION' | 'BACKUP_POWER' | 'CHARGE_FIRST'

export function listDevices(params: {
  page: number
  pageSize: number
  siteId?: number
  keyword?: string
}) {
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
