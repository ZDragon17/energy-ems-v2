import request from './request'

/** 后端 DeviceInstance（GET /api/devices 返回全量数组，不分页） */
export interface DeviceItem {
  id: number
  siteId: number
  productId?: number
  sn: string
  name: string
  protocol?: string
  status: string // online / offline
  lastHeartbeat?: string
}

/** 后端产品模板，category 区分 pcs / inverter / meter / charger */
export interface ProductItem {
  id: number
  name: string
  category: string
}

/** GET /api/devices */
export function getDeviceList() {
  return request<DeviceItem[]>({ url: '/devices' })
}

/** GET /api/devices/{id} */
export function getDevice(id: number | string) {
  return request<DeviceItem>({ url: `/devices/${id}` })
}

/** GET /api/devices/{id}/state 设备影子最新状态（物模型属性 → 值，可能为空对象） */
export function getDeviceState(id: number | string) {
  return request<Record<string, unknown>>({ url: `/devices/${id}/state` })
}

/** GET /api/devices/products 产品模板列表（用于显示设备类型、筛选 PCS） */
export function getProducts() {
  return request<ProductItem[]>({ url: '/devices/products' })
}

/** GET /api/devices/{id}/lifecycle-events 设备履历 */
export function getLifecycleEvents(id: number | string) {
  return request<unknown[]>({ url: `/devices/${id}/lifecycle-events` })
}
