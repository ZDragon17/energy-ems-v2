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
/** 遥测历史分桶点：后端 BigDecimal 序列化为数字，前端统一转 number */
export interface TelemetryPoint {
  time: string
  avg: number | string
  min: number | string
  max: number | string
  count: number
}

export interface TelemetrySeries {
  metric: string
  points: TelemetryPoint[]
}

export interface DeviceTelemetryHistory {
  deviceId: number
  sn: string
  from: string
  to: string
  bucketSeconds: number
  series: TelemetrySeries[]
}

/** GET /api/devices/{id}/telemetry 单设备遥测曲线（新增只读接口，不改变既有契约） */
export function getDeviceTelemetry(id: number | string, hours = 6) {
  return request<DeviceTelemetryHistory>({ url: `/devices/${id}/telemetry?hours=${hours}` })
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
