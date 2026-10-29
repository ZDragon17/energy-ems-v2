import request from './request'

export interface DeviceItem {
  id: string
  name: string
  sn: string
  type: string
  online: boolean
}

export interface DeviceRealtime {
  soc: number
  power: number
  temperature: number
  voltage: number
  current: number
}

/** GET /api/device/list */
export function getDeviceList() {
  return request<DeviceItem[]>({ url: '/device/list' })
}

/** GET /api/device/:id/realtime */
export function getDeviceRealtime(id: string) {
  return request<DeviceRealtime>({ url: `/device/${id}/realtime` })
}

/** POST /api/device/:id/control 远程控制 */
export function deviceControl(id: string, action: 'charge' | 'discharge' | 'stop') {
  return request<void>({
    url: `/device/${id}/control`,
    method: 'POST',
    data: { action }
  })
}
